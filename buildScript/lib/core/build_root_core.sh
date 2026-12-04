#!/bin/bash
# Reuse the proven NF-Core standalone builder, not the legacy patch pipeline.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
bash "$ROOT/buildScript/lib/core/get_source.sh"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
test -n "$SDK"
export ANDROID_NDK_HOME="$SDK/ndk/28.0.13004108"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME" NDK="$ANDROID_NDK_HOME"
export ROOTCORE_ABIS="${ROOTCORE_ABIS:-arm64-v8a armeabi-v7a x86_64}"
OUT="$NF_CORE_CHECKOUT/dist/nf-core-december"
test ! -e "$OUT" || { echo "Unexpected existing build output: $OUT" >&2; exit 1; }
bash "$NF_CORE_CHECKOUT/buildScript/december/build-root.sh"
(cd "$OUT" && sha256sum -c SHA256SUMS)
grep -Fx "source=$NF_CORE_COMMIT" "$OUT/build-info.txt"
for abi in $ROOTCORE_ABIS; do
  dest="$ROOT/app/src/main/jniLibs/$abi"
  mkdir -p "$dest"
  install -m 755 "$OUT/niefigger-sing-box-android-$abi" "$dest/libsingbox.so"
done
mkdir -p "$ROOT/app/libs"
cp "$OUT/build-info.txt" "$ROOT/app/libs/nf-root-build-info.txt"
rm -rf "$OUT"
