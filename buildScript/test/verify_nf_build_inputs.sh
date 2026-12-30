#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source buildScript/lib/core/get_source_env.sh
grep -Fx "source=$NF_CORE_COMMIT" app/libs/nf-root-build-info.txt
grep -Fx "source=$NF_CORE_COMMIT" app/libs/nf-embedded-build-info.txt
grep -E "^tags=.*with_masque(,|$)" app/libs/nf-embedded-build-info.txt
if [[ "$NF_HD3_EMBEDDED" == 1 ]]; then
  grep -E '^tags=.*nf_hd3_vpn(,|$)' app/libs/nf-embedded-build-info.txt
  if grep -q 'nf_hd3_vpn' app/libs/nf-root-build-info.txt; then exit 1; fi
fi
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
unzip -p app/libs/libcore.aar classes.jar > "$stage/classes.jar"
test -s "$stage/classes.jar"
api="$(sed -n 's/^MIN_SDK=//p' hub.properties)"
[[ "$api" =~ ^[0-9]+$ ]]
grep -Fx "api=$api" app/libs/nf-embedded-build-info.txt
python3 - "$api" <<'CHECK_AAR_SDK'
import sys
import xml.etree.ElementTree as ET
import zipfile

with zipfile.ZipFile("app/libs/libcore.aar") as archive:
    sdk = ET.fromstring(archive.read("AndroidManifest.xml")).find("uses-sdk")
    actual = None if sdk is None else sdk.get("{http://schemas.android.com/apk/res/android}minSdkVersion")
    if actual != sys.argv[1]:
        raise SystemExit(f"LibCore AAR minSdk={actual}; expected {sys.argv[1]}")
CHECK_AAR_SDK
mkdir "$stage/classes"
javac -classpath "$stage/classes.jar" -d "$stage/classes" buildScript/test/NfCoreApiContract.java
