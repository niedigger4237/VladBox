#!/usr/bin/env python3
"""Verify packaged NF Core and ROOT helpers for every requested Android ABI."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62)}
HELPERS = ("libasteriskd.so", "libhevtun.so", "libbpf2socks.so", "libbpf-matcher.so")
CORE = ("libsingbox.so", "libgojni.so")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fingerprint(stream, abi):
    with stream:
        header = stream.read(20)
        cls, machine = ABIS[abi]
        require(len(header) == 20 and header[:4] == b"\x7fELF" and
                header[4] == cls and header[5] == 1 and
                int.from_bytes(header[18:20], "little") == machine,
                f"Invalid ELF architecture: {abi}")
        digest = hashlib.sha256(header)
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
        return digest.hexdigest()


def verify_payloads(paths, kind, expected, app):
    require(bool(paths), f"No {kind} files")
    require(kind != "aab" or len(paths) == 1, "Expected exactly one AAB")
    seen = set()
    prefix = "lib/" if kind == "apk" else "base/lib/"
    with zipfile.ZipFile(app / "libs/libcore.aar") as aar:
        require(len(aar.namelist()) == len(set(aar.namelist())), "Duplicate AAR entries")
        for path in paths:
            with zipfile.ZipFile(path) as package:
                names = package.namelist()
                require(len(names) == len(set(names)), f"{path}: duplicate ZIP entries")
                libs = {name for name in names if name.startswith(prefix) and not name.endswith("/")}
                require(all(len(name[len(prefix):].split("/")) == 2 for name in libs),
                        f"{path}: malformed native library path")
                abis = {name[len(prefix):].split("/")[0] for name in libs}
                require(abis and abis <= expected, f"{path}: unexpected ABIs {abis}")
                if kind == "apk":
                    require(len(abis) == 1 and not (seen & abis),
                            f"{path}: expected one distinct ABI per APK")
                else:
                    require(abis == expected, f"{path}: incomplete bundle ABI set")
                    require(not any("/lib/" in name and not name.startswith(prefix)
                                    for name in names if name.endswith(".so")),
                            f"{path}: unexpected native module")
                for abi in sorted(abis):
                    for lib in CORE + HELPERS:
                        name = prefix + abi + "/" + lib
                        require(name in libs, f"{path}: missing {name}")
                        actual = fingerprint(package.open(name), abi)
                        if lib == "libsingbox.so":
                            source = fingerprint((app / "src/main/jniLibs" / abi / lib).open("rb"), abi)
                        elif lib == "libgojni.so":
                            source = fingerprint(aar.open(f"jni/{abi}/{lib}"), abi)
                        else:
                            # AGP may strip helper symbols; verify presence and architecture,
                            # not byte equality for those four binaries.
                            continue
                        require(actual == source, f"{path}: {name} does not match verified input")
                seen.update(abis)
                print(f"Verified {kind.upper()} payload: {path} ({', '.join(sorted(abis))})")
    require(seen == expected, f"Missing ABIs: {expected - seen}")


def verify_signatures(paths, kind):
    if kind == "apk":
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        require(sdk, "Android SDK not configured")
        signer = Path(sdk) / "build-tools/35.0.1/apksigner"
        for path in paths:
            subprocess.run([str(signer), "verify", "--print-certs", str(path)], check=True)
    else:
        for path in paths:
            result = subprocess.run(["jarsigner", "-verify", str(path)], check=True,
                                    text=True, capture_output=True,
                                    env={**os.environ, "LC_ALL": "C"})
            print(result.stdout, result.stderr)
            require("jar verified." in result.stdout and "jar is unsigned" not in result.stdout
                    and "unsigned entries" not in result.stdout,
                    f"{path}: AAB signature not verified")


def self_test():
    def elf(abi):
        cls, machine = ABIS[abi]
        return b"\x7fELF" + bytes([cls, 1]) + bytes(12) + machine.to_bytes(2, "little") + b"fixture"

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        app = root / "app"
        (app / "libs").mkdir(parents=True)
        with zipfile.ZipFile(app / "libs/libcore.aar", "w") as aar:
            for abi in ABIS:
                aar.writestr(f"jni/{abi}/libgojni.so", elf(abi))
                path = app / "src/main/jniLibs" / abi / "libsingbox.so"
                path.parent.mkdir(parents=True)
                path.write_bytes(elf(abi))

        def write(path, prefix, abis, missing=None, changed=None, wrong_arch=None):
            with zipfile.ZipFile(path, "w") as package:
                for abi in abis:
                    for lib in CORE + HELPERS:
                        if (abi, lib) == missing:
                            continue
                        data = elf("x86_64" if (abi, lib) == wrong_arch else abi)
                        if (abi, lib) == changed:
                            data += b"changed"
                        package.writestr(f"{prefix}{abi}/{lib}", data)
            return path

        def rejects(paths, kind, expected):
            try:
                verify_payloads(paths, kind, expected, app)
            except (ValueError, KeyError):
                return
            raise AssertionError("Invalid package accepted")

        expected = set(ABIS)
        apks = [write(root / f"{abi}.apk", "lib/", [abi]) for abi in ABIS]
        verify_payloads(apks, "apk", expected, app)
        verify_payloads(apks[:1], "apk", {"arm64-v8a"}, app)
        bundle = write(root / "all.aab", "base/lib/", ABIS)
        verify_payloads([bundle], "aab", expected, app)
        rejects(apks[:2], "apk", expected)
        rejects(apks + apks[:1], "apk", expected)
        rejects([write(root / "wrong.apk", "lib/", ABIS)], "apk", expected)
        rejects([write(root / "missing.apk", "lib/", ["arm64-v8a"],
                       missing=("arm64-v8a", "libhevtun.so"))], "apk", {"arm64-v8a"})
        rejects([write(root / "changed.apk", "lib/", ["arm64-v8a"],
                       changed=("arm64-v8a", "libsingbox.so"))], "apk", {"arm64-v8a"})
        rejects([write(root / "changed.aab", "base/lib/", ABIS,
                       changed=("x86_64", "libgojni.so"))], "aab", expected)
        rejects([write(root / "wrongarch.apk", "lib/", ["arm64-v8a"],
                       wrong_arch=("arm64-v8a", "libbpf2socks.so"))], "apk", {"arm64-v8a"})
        rejects([write(root / "partial.aab", "base/lib/", ["arm64-v8a"])], "aab", expected)
        print("NF Core payload self-tests passed")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--kind", choices=("apk", "aab"))
    parser.add_argument("--path", type=Path)
    parser.add_argument("--abis", nargs="+", choices=ABIS)
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    if not (args.kind and args.path and args.abis):
        parser.error("--kind, --path and --abis are required")
    paths = sorted(args.path.rglob("*." + args.kind)) if args.path.is_dir() else [args.path]
    verify_payloads(paths, args.kind, set(args.abis), Path("app"))
    verify_signatures(paths, args.kind)


if __name__ == "__main__":
    main()
