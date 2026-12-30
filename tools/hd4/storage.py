"""HD4 local artifact retention. Only known generated files are eligible."""
from contextlib import contextmanager
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import time
from zipfile import ZipFile, BadZipFile

APK = "NieFigger-Hub-Preview-Build-arm64-v8a.apk"
REV = re.compile(r"[0-9a-f]{40}")
ARCHIVES = {
    "android-ndk-r25-windows.zip": "ndk/25.0.8775105",
    "android-ndk-r28-windows.zip": "ndk/28.0.13004108",
    "avd35.zip": "system-images/android-35/google_apis/x86_64",
    "build-tools_r35.0.1_windows.zip": "build-tools/35.0.1",
    "build-tools_r36_windows.zip": "build-tools/36.0.0",
    "cmake-3.22.1-windows.zip": "cmake/3.22.1",
    "commandlinetools-win-11076708_latest.zip": "cmdline-tools/12.0",
    "emulator.zip": "emulator",
    "platform-35_r02.zip": "platforms/android-35",
    "platform-36_r02.zip": "platforms/android-36",
    "platform-tools_r37.0.3-win.zip": "platform-tools",
}
TEMP = ("tmp/classes.jar", "tmp/NfCoreApiContract.class", "bin/focus.exe",
        "bin/hdvpn.test.exe", "bin/masque42.exe", "bin/wireguard.linux.test",
        "bin/libcore.linux.test", "junit.cpio.gz", "posix.cpio.gz")
LOG = re.compile(r"(?:hub-\d{8}-\d{6}|(?:build|compile|signed|go-suite|go-unit|apk|jvm|focus|"
                 r"test|avd|bind|masque|doctor|final|junit-posix|junit-posix-err)\d*[a-z]?)\.log")
DAY = 86400


def size(n):
    return f"{n:,} B ({n / 1048576:.2f} MiB)"


def linked(st):
    return stat.S_ISLNK(st.st_mode) or bool(getattr(st, "st_file_attributes", 0) & 0x400)


def safe(root, path):
    if not path.is_relative_to(root) or ".." in path.parts or ".git" in path.parts:
        return False
    try:
        current = root
        if linked(current.lstat()) or not root.is_dir():
            return False
        for part in path.relative_to(root).parts:
            current /= part
            if linked(current.lstat()):
                return False
        return path.resolve(strict=True).is_relative_to(root.resolve(strict=True))
    except (OSError, RuntimeError):
        return False


def regular(root, path):
    return safe(root, path) and path.is_file() and path.stat().st_nlink == 1


@contextmanager
def exclusive(work):
    # One OS-owned byte lock for both repositories. Process exit releases it.
    path = work / "hd4.lock"
    if not safe(work.parent, work) or (os.path.lexists(path) and not regular(work, path)):
        raise ValueError("Unsafe HD4 lock path")
    with path.open("a+b") as f:
        if f.tell() == 0:
            f.write(b"1")
            f.flush()
        f.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as e:
            raise ValueError("HD4 build or cleanup in progress") from e
        yield


def external_build():
    # Also refuse a manual Gradle wrapper or Go build outside hd4.ps1.
    if os.name != "nt":
        return False
    script = """$ErrorActionPreference='Stop'
    $p = Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='go.exe' OR Name='gomobile-matsuri.exe'"
    foreach ($i in $p) {
        if ($i.Name -eq 'gomobile-matsuri.exe' -or
            ($i.Name -eq 'go.exe' -and $i.CommandLine -match '\\s(build|test|install|run)\\s') -or
            ($i.Name -eq 'java.exe' -and $i.CommandLine -match 'GradleWrapperMain|org.gradle.launcher.GradleMain')) {exit 2}
    }
    exit 0"""
    return subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20).returncode != 0


def tree_bytes(path):
    # Logical file lengths, without following Windows junctions or reading file data.
    total = 0
    pending = [path]
    while pending:
        try:
            with os.scandir(pending.pop()) as entries:
                for item in entries:
                    if item.name == ".git":
                        continue
                    info = item.stat(follow_symlinks=False)
                    if linked(info):
                        continue
                    if stat.S_ISDIR(info.st_mode):
                        pending.append(item.path)
                    elif stat.S_ISREG(info.st_mode):
                        total += info.st_size
        except (FileNotFoundError, PermissionError):
            continue
    return total


def extracted(work, archive, refs):
    # No extraction and no paths from an archive ever become deletion targets.
    try:
        label = archive.stem
        sdk = ARCHIVES.get(archive.name)
        if not sdk and label not in refs:
            return False
        with ZipFile(archive) as package:
            files = [f for f in package.infolist() if not f.is_dir()]
            if not files:
                return False
            if not sdk and [f.filename for f in files] != [APK]:
                return False
            parents = set()
            for member in files:
                parts = member.filename.split("/")
                if any(n in ("", ".", "..") or "\\" in n or ":" in n for n in parts):
                    return False
                if sdk:
                    if not archive.name.startswith("cmake-"):
                        parts = parts[1:]
                    dest = work / "sdk" / sdk / Path(*parts)
                else:
                    dest = work / label / APK
                if dest.parent not in parents:
                    if not safe(work, dest.parent):
                        return False
                    parents.add(dest.parent)
                info = dest.lstat()
                if (linked(info) or not stat.S_ISREG(info.st_mode) or info.st_nlink != 1
                        or info.st_size != member.file_size):
                    return False
                with package.open(member) as original, dest.open("rb") as installed:
                    digest = hashlib.file_digest(installed, "sha256").hexdigest()
                    if digest != hashlib.file_digest(original, "sha256").hexdigest():
                        return False
                    if not sdk and digest != refs[label]:
                        return False
            return True
    except (OSError, BadZipFile, RuntimeError, ValueError, EOFError):
        return False


@dataclass(frozen=True)
class Item:
    path: Path
    category: str
    info: os.stat_result


def signed(hd):
    base = hd.WORK / "Preview"
    found = []
    if safe(hd.ROOT, base):
        for folder in base.iterdir():
            if not (REV.fullmatch(folder.name) or re.fullmatch("local-[a-f0-9]{64}", folder.name)):
                continue
            apk = folder / APK
            if not regular(hd.ROOT, apk):
                continue
            try:
                hd.verify(apk)
                found.append(apk)
            except (ValueError, subprocess.CalledProcessError):
                print("Preserved unverified package", folder.name)
    return sorted(found, key=lambda p: (p.stat().st_mtime_ns, p.parent.name), reverse=True)


def save_signed(hd, apk, dest):
    hd.verify(apk)
    if not safe(hd.ROOT, hd.WORK) or not regular(hd.ROOT, apk):
        raise ValueError("Unsafe APK source")
    for directory in (dest.parent.parent, dest.parent):
        directory.mkdir(exist_ok=True)
        if not safe(hd.ROOT, directory):
            raise ValueError("Unsafe APK destination")
    if not os.path.lexists(dest):
        with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
            copy = Path(tmp) / APK
            shutil.copyfile(apk, copy)
            hd.verify(copy)
            if hd.sha(copy) != hd.sha(apk):
                raise ValueError("Incomplete APK copy")
            copy.rename(dest)
    if not regular(hd.ROOT, dest) or hd.sha(dest) != hd.sha(apk):
        raise ValueError("Refusing to replace an existing APK")


def ensure_rollback(hd, releases):
    rollback = hd.WORK / "rollback" / APK
    if not os.path.lexists(rollback):
        # Freeze the previous verified Preview, independently of future rotation.
        prior = releases[1] if len(releases) > 1 else hd.reference("HD4")
        save_signed(hd, prior, rollback)
    if not regular(hd.ROOT, rollback):
        raise ValueError("Unsafe rollback path")
    hd.verify(rollback)
    print("Rollback", rollback, hd.sha(rollback))


def plan(hd, prune, releases):
    work = hd.WORK
    tracked = set()
    for root in (hd.ROOT, hd.CORE):
        if not safe(root.parent, root):
            raise ValueError("Unsafe repository path")
        names = hd.run("git", "ls-files", "-z", cwd=root, capture=True)
        tracked.update(root / n for n in names.split("\0") if n)
    items = []

    def add(path, category):
        root = hd.ROOT if path.is_relative_to(hd.ROOT) else hd.CORE
        if (path not in tracked and regular(root, path) and not os.path.lexists(str(path) + ".keep")
                and not os.path.lexists(path.parent / ".keep")):
            items.append(Item(path, category, path.stat()))

    for name in TEMP:
        add(work / name, "intermediate")
    for name in (*ARCHIVES, *(s + ".zip" for s in hd.REFS)):
        archive = work / "downloads" / name
        if regular(hd.ROOT, archive):
            print("Checking unpacked files", name, flush=True)
            if extracted(work, archive, hd.REFS):
                add(archive, "verified ZIP")
    # Preserve the current Gradle output for incremental assembly.
    meta = hd.OUT / "output-metadata.json"
    if regular(hd.ROOT, meta):
        active = {e["outputFile"] for e in json.loads(meta.read_text())["elements"]}
        for apk in hd.OUT.glob("NieFigger-Hub-Preview-Build-*-unsigned.apk"):
            if apk.name not in active and re.fullmatch(
                    r"NieFigger-Hub-Preview-Build-(arm64-v8a|x86_64|armeabi-v7a|universal)-unsigned.apk", apk.name):
                add(apk, "old unsigned")
    if not prune:
        return items
    for apk in releases[3:]:
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
            sibling = apk.with_name(APK.replace("arm64-v8a", abi))
            if not regular(hd.ROOT, sibling):
                continue
            try:
                if sibling != apk:
                    hd.verify(sibling, abi)
            except (ValueError, subprocess.CalledProcessError):
                continue
            add(sibling, "old verified Preview")
            sidecar = sibling.with_suffix(".apk.sha256")
            if regular(hd.ROOT, sidecar) and sidecar.read_text().strip() == hd.sha(sibling) + "  " + sibling.name:
                add(sidecar, "old digest")

    state = work / "aar.json"
    if regular(hd.ROOT, state) and regular(hd.ROOT, hd.AAR):
        info = json.loads(state.read_text())
        current = info["inputs"]["rev"]
        if REV.fullmatch(current) and hd.sha(hd.AAR) == info["sha256"]:
            for root in (work, hd.CORE / ".hd4"):
                cache = root / "core-cache"
                if safe(root.parent, cache):
                    for folder in cache.iterdir():
                        if REV.fullmatch(folder.name) and folder.name != current:
                            for name in ("libcore.aar", "nf-embedded-build-info.txt", "core.test.exe"):
                                add(folder / name, "old private Core cache")
    cutoff = time.time() - 30 * DAY
    for root in (work, hd.CORE / ".hd4"):
        if not safe(root.parent, root):
            continue
        for path in root.iterdir():
            if LOG.fullmatch(path.name) and regular(root, path) and path.stat().st_mtime < cutoff:
                add(path, "log >30d")
        traces = root / "traces"
        if safe(root, traces):
            for case in traces.iterdir():
                closed = case / "CLOSED"
                if not regular(root, closed) or closed.stat().st_mtime >= cutoff:
                    continue
                if os.path.lexists(case / "OPEN") or os.path.lexists(case / ".keep"):
                    continue
                for path in case.glob("*.log"):
                    if regular(case, path) and path.stat().st_mtime < cutoff:
                        add(path, "closed trace >30d")
    return items


def manage(hd, action, dry=False, built=None):
    """Caller holds exclusive() for all mutations, from before compilation."""
    preview_only = action == "storage" or dry
    if not preview_only and external_build():
        raise ValueError("Another build is active or process state is unavailable")
    if (hd.ROOT.name != "VladBox-HD4" or hd.CORE != hd.ROOT.parent / "NieFigger-Core-HD4"
            or hd.WORK != hd.ROOT / ".hd4" or not safe(hd.ROOT, hd.WORK)
            or not safe(hd.CORE.parent, hd.CORE)):
        raise ValueError("Unsafe HD4 workspace")
    if built is not None:
        save_signed(hd, built, hd.WORK / "Preview" / ("local-" + hd.sha(built)) / APK)
    releases = signed(hd)
    print("Keeping Preview:", *(apk.parent.name for apk in releases[:3]))
    if action == "storage":
        for root in (hd.ROOT, hd.CORE):
            print(root.name, "excluding .git", size(tree_bytes(root)), flush=True)
    disk = shutil.disk_usage(hd.ROOT)
    print("Volume used", size(disk.used), "free", size(disk.free), flush=True)
    items = plan(hd, action != "clean", releases)
    for item in items:
        print(item.category, size(item.info.st_size), item.path)
    total = sum(item.info.st_size for item in items)
    print("Candidates", len(items), size(total), flush=True)
    if preview_only:
        print("Read only. Released 0 B")
        return
    if action != "clean":
        ensure_rollback(hd, releases)
    if items and external_build():
        raise ValueError("Build detected before deletion")
    freed = 0
    for item in items:
        path = item.path
        root = hd.ROOT if path.is_relative_to(hd.ROOT) else hd.CORE
        if (not regular(root, path) or os.path.lexists(str(path) + ".keep")
                or os.path.lexists(path.parent / ".keep")):
            continue
        if item.category == "closed trace >30d" and (
                os.path.lexists(path.parent / "OPEN") or not regular(root, path.parent / "CLOSED")):
            continue
        st = path.stat()
        if (not os.path.samestat(st, item.info) or st.st_size != item.info.st_size
                or st.st_mtime_ns != item.info.st_mtime_ns):
            print("Preserved changed item", path)
            continue
        try:
            path.unlink()
            freed += st.st_size
        except OSError:
            print("Preserved busy item", path)
    print("Released", size(freed), "Volume free", size(shutil.disk_usage(hd.ROOT).free))
