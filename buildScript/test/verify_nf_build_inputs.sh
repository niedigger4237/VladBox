#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source buildScript/lib/core/get_source_env.sh
grep -Fx "source=$NF_CORE_COMMIT" app/libs/nf-root-build-info.txt
grep -Fx "source=$NF_CORE_COMMIT" app/libs/nf-embedded-build-info.txt
grep -E "^tags=.*with_masque(,|$)" app/libs/nf-embedded-build-info.txt
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
unzip -p app/libs/libcore.aar classes.jar > "$stage/classes.jar"
test -s "$stage/classes.jar"
mkdir "$stage/classes"
javac -classpath "$stage/classes.jar" -d "$stage/classes" buildScript/test/NfCoreApiContract.java
