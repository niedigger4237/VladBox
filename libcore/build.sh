#!/bin/bash

source ../buildScript/lib/core/get_source_env.sh
export GOTOOLCHAIN=local GOWORK=off
source ./env_java.sh || true
source ../buildScript/init/env_ndk.sh

BUILD=".build"

rm -rf $BUILD/android \
  $BUILD/java \
  $BUILD/javac-output \
  $BUILD/src

if [ -z "$GOPATH" ]; then
  GOPATH=$(go env GOPATH)
fi

# Validate after sync_gomod.sh and immediately before gomobile bind.
bash ./verify_utls.sh "$PWD" || exit 1

export GOBIND=gobind-matsuri
SB_VERSION="$SING_BOX_TAG"
LDFLAGS_SHARED="$(cat "$NF_CORE_SOURCE/sing-box/release/LDFLAGS")" || exit 1
SB_VERSION="${SB_VERSION#v}"
# Experimental NaiveProxy/Cronet build. Keep the existing API-21 build
# available until the Android linker and APK packaging are verified.
TAGS="with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0,with_masque"
if [[ "${NF_S13_PREVIEW:-0}" == 1 ]]; then TAGS="$TAGS,s13"; fi
# Run portable DNS tests against the synchronized production module before
# gomobile bind. File-list mode avoids Android-only bridge dependencies;
# use host tags (Cronet is only needed for the Android artifact).
GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 \
  go test -count=1 -tags "$TAGS" -v dns_box.go dns_box_test.go selector_dns.go selector_dns_test.go || exit 1
GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 \
  go test -count=1 -tags "$TAGS" -v srs_download.go srs_download_test.go || exit 1
ANDROID_API=21
if [ "${NATIVE_NAIVE:-0}" = 1 ]; then
  TAGS="$TAGS,with_naive_outbound"
  ANDROID_API=24
fi
"$GOPATH"/bin/gomobile-matsuri bind -v -androidapi "$ANDROID_API" ${LIBCORE_TARGETS:+-target=$LIBCORE_TARGETS} -cache "$(realpath $BUILD)" -trimpath -ldflags="-s -w -X github.com/sagernet/sing-box/constant.Version=${SB_VERSION} $LDFLAGS_SHARED" -tags="$TAGS" . || exit 1
rm -r libcore-sources.jar

proj=../app/libs
mkdir -p $proj
cp -f libcore.aar $proj
printf 'source=%s\nversion=%s\ntags=%s\n' "$NF_CORE_COMMIT" "$SB_VERSION" "$TAGS" > "$proj/nf-embedded-build-info.txt"
echo ">> install $(realpath $proj)/libcore.aar"
