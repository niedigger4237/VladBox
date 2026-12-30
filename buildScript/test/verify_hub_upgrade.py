"""Check the signed arm64 package before distributing a Hub Preview."""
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


# S73 arm64 (run 52695971297), independently checked in run 52703403281.
# This is the public signing certificate fingerprint, not an APK digest.
S73 = ("com.niefigger.hub", "3ac86cd5e5591b4cf7c51b0fa2e90becfe19551dd90bb32943fc4830ef859b69", 1100)


def identity(tools, path):
    apk, = Path(path).rglob("*arm64-v8a*.apk")
    with zipfile.ZipFile(apk) as bundle:
        if not any(re.fullmatch("lib/arm64-v8a/[^/]+[.]so", f) for f in bundle.namelist()):
            raise ValueError("Missing arm64 native libraries")
    certs = run(tools / "apksigner", "verify", "--verbose", "--print-certs", apk)
    # Build-tools 37 prefixes its signer records with the APK signature scheme.
    # Ignore public key digests. All reported signing schemes must agree.
    fields = [line.strip() for line in certs.splitlines() if "SHA-256" in line and "Signer" in line]
    digests = {m.group(1).lower() for line in fields
               if (m := re.search(r"\bcertificate SHA-256 digest:\s*([a-fA-F0-9]{64})$", line))}
    if len(digests) != 1:
        raise ValueError("Expected exactly one APK signing certificate")
    signer, = digests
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
    package, signer, version = identity(tools, sys.argv[1])
    if (package, signer) != S73[:2] or version < S73[2]:
        raise ValueError("Package, signer or version not compatible with S73")
    if len(sys.argv) > 2:
        if (package, signer, version) != identity(tools, sys.argv[2]):
            raise ValueError("WG15.8 package, certificate or versionCode changed")
        notice("Exact WG15.8 arm64 identity match")
    notice(f"S73 update compatible: {package} versionCode={version}")


if __name__ == "__main__":
    try:
        main()
    except Exception as failure:
        print(f"::error::{type(failure).__name__} {str(failure).splitlines()[:2]}")
        sys.exit(1)
