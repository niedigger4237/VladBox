#!/usr/bin/env python3
"""Check OSS release metadata, signing continuity and ABI-specific asset names."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}
CERT = "3ac86cd5e5591b4cf7c51b0fa2e90becfe19551dd90bb32943fc4830ef859b69"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def run(*args):
    return subprocess.check_output(args, text=True, encoding="utf-8")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--path", type=Path, required=True)
    p.add_argument("--version", required=True)
    p.add_argument("--code", type=int, required=True)
    p.add_argument("--output", type=Path, required=True)
    args = p.parse_args()
    require(re.fullmatch(r"[A-Za-z0-9._-]+", args.version), "Unsafe version")
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.1"
    paths = sorted(args.path.rglob("*.apk"))
    require(len(paths) == 3, "Expected exactly three ABI-specific APKs")
    require(not args.output.exists(), "Output directory already exists")
    args.output.mkdir()
    seen = set()
    checksums = []
    for path in paths:
        badging = run(str(tools / "aapt2"), "dump", "badging", str(path))
        package = next(line for line in badging.splitlines() if line.startswith("package: "))
        fields = dict(re.findall(r"(\w+)='([^']*)'", package))
        require(fields.get("name") == "com.niefigger.hub", f"{path}: application ID mismatch")
        require(fields.get("versionName") == args.version, f"{path}: versionName mismatch: {fields}")
        require(fields.get("versionCode") == str(args.code), f"{path}: versionCode mismatch: {fields}")
        sdk_lines = set(badging.splitlines())
        require({"minSdkVersion:'29'", "targetSdkVersion:'35'"} <= sdk_lines,
                f"{path}: expected minSdk 29 and targetSdk 35")
        require("application-debuggable" not in badging, f"{path}: debuggable release")
        signer = run(str(tools / "apksigner"), "verify", "--print-certs", str(path))
        certs = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)", signer)
        require([c.lower() for c in certs] == [CERT], f"{path}: signing certificate mismatch")
        with zipfile.ZipFile(path) as archive:
            abis = {name.split("/")[1] for name in archive.namelist()
                    if name.startswith("lib/") and name.endswith(".so")}
        require(len(abis) == 1 and abis <= ABIS and not (seen & abis),
                f"{path}: invalid or duplicate ABI {abis}")
        abi = next(iter(abis))
        seen.add(abi)
        dest = args.output / f"NieFigger-Hub-{args.version}-{abi}.apk"
        shutil.copyfile(path, dest)
        with dest.open("rb") as f:
            digest = hashlib.file_digest(f, "sha256").hexdigest()
        checksums.append(f"{digest}  {dest.name}\n")
        print(f"Verified {dest.name}: package={fields['name']} version={args.version} code={args.code} cert={CERT}")
    require(seen == ABIS, "Incomplete release ABI coverage")
    (args.output / "SHA256SUMS.txt").write_text("".join(sorted(checksums)), encoding="utf-8")


if __name__ == "__main__":
    main()
