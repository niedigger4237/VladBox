"""Check the signed arm64 package before distributing a Hub Preview."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile


def notice(message):
    print(f"::notice title=arm64::{message}", flush=True)


def run(tool, *args):
    result = subprocess.run([tool, *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            encoding="utf-8", errors="replace")
    if result.returncode != 0:
        raise ValueError(f"{tool.name} failed ({result.returncode}): {result.stderr[:260]} {result.stdout[:180]}")
    return result.stdout


def identity(tools, path, expected):
    apk, = Path(path).rglob("*arm64-v8a*.apk")
    with apk.open("rb") as data:
        digest = hashlib.file_digest(data, "sha256").hexdigest()
    notice(f"{path} {apk.name} SHA256={digest}")
    if digest != expected:
        raise ValueError(f"Unexpected {path} APK")
    with zipfile.ZipFile(apk) as bundle:
        if not any(re.fullmatch("lib/arm64-v8a/[^/]+[.]so", f) for f in bundle.namelist()):
            raise ValueError("Missing arm64 native libraries")
    certs = run(tools / "apksigner", "verify", "--verbose", "--print-certs", apk)
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest:\s*([a-fA-F0-9]{64})\s*$", certs, re.M)
    if len(digests) != 1:
        fields = [line.split(":")[0] for line in certs.splitlines() if "SHA-256" in line]
        raise ValueError(f"Expected a single APK signer, found fields {fields[:6]}")
    signer = digests[0].lower()
    notice(f"{path} signer SHA256={signer}")
    meta = run(tools / "aapt2", "dump", "badging", apk)
    line = next(line for line in meta.splitlines() if line.startswith("package:"))
    notice(f"{path} {line[:120]}")
    package = re.search(r"\bname='([.\w]+)'", line).group(1)
    version = int(re.search(r"\bversionCode='(\d+)'", line).group(1))
    return package, signer, version


def main():
    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools"
    tools = max((p for p in sdk.iterdir() if re.fullmatch(r"\d+\.\d+\.\d+", p.name)
                 and all((p / binary).is_file() for binary in ("apksigner", "aapt2"))),
                key=lambda p: tuple(map(int, p.name.split("."))))
    notice(f"SDK build-tools {tools.name}")
    old = identity(tools, "baseline", "b0efc2dc7d65fbf03040edcf8160f225c759874041277859433e8180f9aae737")
    new = identity(tools, "preview", "2797b87abb81f75a06e3d630ea15b888987f81dbda4213b183afc14c9e25bc58")
    if new[:2] != old[:2] or new[2] < old[2]:
        raise ValueError("Package, signer or version not compatible with S73")
    notice(f"Matching package {new[0]} and signer, versionCode {old[2]} to {new[2]}")


if __name__ == "__main__":
    try:
        main()
    except Exception as failure:
        print(f"::error::{type(failure).__name__} {str(failure).splitlines()[:2]}")
        sys.exit(1)
