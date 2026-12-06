#!/usr/bin/env python3
"""One-time private Binder class rename; preserve all methods and parcel layouts."""
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
BASE = "f34fb8cd7d25bb5cce0ced2ce3517efdd25b5862"
TOKEN = re.compile(r"\bISagerNetService(Callback)?\b")
GUARD = "buildScript/test/verify_namespace_contract.py"
SELF = "buildScript/test/rename_binder_once.py"
WORKFLOW = ".github/workflows/binder-rebrand-once.yml"

def rename(text):
    return TOKEN.sub(lambda match: "IHubService" + (match.group(1) or ""), text)

def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args]).decode()

def anchor(text, old, new):
    assert old in text, old
    return text.replace(old, new)

def main():
    assert git("branch", "--show-current").strip() == "refactor/namespace-rebrand"
    assert not git("status", "--porcelain")
    changed = occurrences = 0
    for path in git("ls-files", "-z").split("\0"):
        if not path or path in (GUARD, SELF, WORKFLOW):
            continue
        file = ROOT / path
        if not file.is_file() or not path.startswith(("app/src/", "buildScript/", "buildSrc/", ".github/workflows/")):
            continue
        if file.suffix not in (".kt", ".java", ".kts", ".xml", ".aidl", ".py", ".sh", ".yml", ".yaml", ".pro", ".gradle"):
            continue
        before = file.read_text(encoding="utf-8")
        after = rename(before)
        if before == after:
            continue
        for i, line in enumerate(before.splitlines(), 1):
            if TOKEN.search(line):
                print(f"RENAME {path}:{i}: {line.strip()}")
        file.write_text(after, encoding="utf-8")
        changed += 1
        occurrences += len(TOKEN.findall(before))
    aidl = ROOT / "app/src/main/aidl/com/niefigger/hub/aidl"
    for name in ("ISagerNetService.aidl", "ISagerNetServiceCallback.aidl"):
        src = aidl / name
        dst = aidl / rename(name)
        assert src.is_file() and not dst.exists()
        src.rename(dst)
    guard = ROOT / GUARD
    code = guard.read_text()
    code = anchor(code, "def rename_database(content):\n",
        'def rename_binder(content):\n    return re.sub(r"\\bISagerNetService(Callback)?\\b", lambda match: "IHubService" + (match.group(1) or ""), content)\n\n\ndef rename_database(content):\n')
    code = anchor(code, "Only the namespace may differ.", "Only reviewed namespace and interface names may differ.")
    code = anchor(code, "current = read(directory + new_path + name)\n            require(old.replace(OLD[0], PREFIX) == current,",
        "current = read(directory + new_path + rename_binder(name))\n            require(rename_binder(old.replace(OLD[0], PREFIX)) == current,")
    code = anchor(code, '        for interface in ("ISagerNetService", "ISagerNetServiceCallback"):', '        for interface in ("IHubService", "IHubServiceCallback"):')
    code = anchor(code, '"ISagerNetService.Stub()"', '"IHubService.Stub()"')
    code = anchor(code, '"ISagerNetService.Stub.asInterface(binder)"', '"IHubService.Stub.asInterface(binder)"')
    code = anchor(code, '"ISagerNetServiceCallback.Stub()"', '"IHubServiceCallback.Stub()"')
    code = anchor(code, "4 AIDL declarations and 2 parcel layouts unchanged except namespace", "4 AIDL declarations and 2 parcel layouts unchanged except reviewed names")
    for var in ("content", "code", "previous", "expected"):
        before = f"rename_database(rename_connection(rename_application({var})))"
        code = anchor(code, before, f"rename_binder({before})")
    code = anchor(code, 'read(path + "HubConnection.kt") == rename_connection(previous)',
        'read(path + "HubConnection.kt") == rename_binder(rename_connection(previous))')
    fence = r'''
def verify_binder_identity():
    previous_ref = "f34fb8cd7d25bb5cce0ced2ce3517efdd25b5862"
    root = "app/src/main/aidl/com/niefigger/hub/aidl/"
    for old in ("ISagerNetService.aidl", "ISagerNetServiceCallback.aidl",
                "SpeedDisplayData.aidl", "TrafficData.aidl"):
        before = git("show", previous_ref + ":" + root + old)
        require(read(root + rename_binder(old)) == rename_binder(before),
                "AIDL method/parcel declaration changed: " + old)
        if rename_binder(old) != old:
            require(not (ROOT / (root + old)).exists(), "Duplicate old AIDL: " + old)
    java = "app/src/main/java/com/niefigger/hub/"
    for name in ("bg/BaseService.kt", "bg/HubConnection.kt", "aidl/SpeedDisplayData.kt", "aidl/TrafficData.kt"):
        require(read(java + name) == rename_binder(git("show", previous_ref + ":" + java + name)),
                "Binder endpoint behavior or parcel format changed: " + name)
    for source in git("ls-files", "-z", "app/src", "buildSrc", "buildScript/experiments",
                      "buildScript/test/transport-jvm", ".github/workflows").split("\0"):
        if not source.endswith((".kt", ".java", ".kts", ".xml", ".aidl", ".yml", ".yaml", ".sh", ".pro")):
            continue
        require(not re.search(r"\bISagerNetService(Callback)?\b", read(source)),
                "Unmigrated Binder interface: " + source)
    print("IHubService and IHubServiceCallback: exact declarations, endpoints and parcel layouts verified")

'''
    code = anchor(code, 'if __name__ == "__main__":', fence + '\nif __name__ == "__main__":')
    code = anchor(code, "    verify_database_identity()\n", "    verify_database_identity()\n    verify_binder_identity()\n")
    guard.write_text(code)
    with (ROOT / "docs/namespace-rebrand.md").open("a") as out:
        out.write("\n## Phase 11.4.4: private Binder interface identities\n\nRename ISagerNetService and ISagerNetServiceCallback to IHubService and IHubServiceCallback in one atomic change. Preserve ordered method declarations, oneway flags, callback registration, numeric connection IDs, data types and both parcel layouts. The private Binder descriptors intentionally change with the interface names; both endpoints belong to the same APK and all registered VPN/ROOT/proxy services are non-exported. Historical service actions and manifest components remain stable. Existing checks now normalize the reviewed interface rename, and the dedicated guard compares both endpoints with the exact preceding implementation. Generated AIDL code and live Binder behavior still need Android compilation and device testing.\n")
    print(f"Binder rename: {changed} files, {occurrences} identifier occurrences, 2 AIDL files moved")

if __name__ == "__main__":
    main()
