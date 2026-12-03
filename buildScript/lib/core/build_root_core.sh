#!/bin/bash
# Builds the external sing-box (sing-box-extended + NekoBox patches) used by the
# root modes and drops it into jniLibs as libsingbox.so (extracted on install, see
# useLegacyPackaging). Needs ANDROID_NDK_HOME and the sources from get_source.sh.
set -e
source "buildScript/init/env.sh"
source "buildScript/lib/core/get_source_env.sh"

ROOT="$(pwd)"
SB="$ROOT/../sing-box"
TAGS="with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0"
# Only Android builds get Cronet. Host-side tests keep the existing tags
# and do not require the Linux Chromium toolchain.
ANDROID_TAGS="$TAGS,nf_root_android_dns"
if [ "${NATIVE_NAIVE:-0}" = 1 ]; then
  ANDROID_TAGS="$ANDROID_TAGS,with_naive_outbound"
fi
API=24
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"

# Verify the actual module selected by Go and its serialized ClientHello.
bash "$ROOT/libcore/verify_utls.sh" "$SB"
# Test the actual selected module without privileged netlink operations.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerAndroidRuleGroups
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFigger(FirefoxFingerprint|RealityHybridOffer|RealityHybridRequiredRejectsUnsupportedFingerprint|RealityMldsa65)$' -v ./common/tls )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerVlessRecordBounds$' -v ./protocol/vless/encryption )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerXHTTPAutoMode$' -v ./transport/v2rayxhttp )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^(TestNieFigger(NetworkPauseRecovery|PlatformMonitorNoPause)|TestDisconnectedTCPHalfClose)$' -v ./route )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerRootDial' -v ./common/dialer )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerRootBind' -v ./protocol/wireguard )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerAndroidNetworkRefresh' -v ./adapter )

# Test the actual selected WireGuard dependency, including byte order and packet offset.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerReserved' -v github.com/sagernet/wireguard-go/internal/nfreserved )

# Verify the core's JSON decoder accepts the Android byte array.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerReservedJSON$' -v ./option )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -v ./common/chainstats )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerChainRoutedCounters$' -v ./common/trafficcontrol )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerChainClientBindCounters$' -v ./transport/wireguard )
# Compile the real CPS parser and builders without unrelated stale upstream device tests.
( cd "$SB/../wireguard-nf" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerCPS' -v device/obf*.go device/nf_cps_test.go )
( cd "$SB/../wireguard-nf" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -run '^TestNieFigger(HandshakeDetector|Recovery)' -v device/nf_handshake_detector.go device/nf_handshake_detector_test.go device/nf_handshake_recovery_policy.go device/nf_handshake_recovery_test.go )
( cd "$SB/../wireguard-nf" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=100 -run '^TestNieFiggerTimerPause' -v device/nf_timer_pause.go device/nf_timer_pause_test.go )

# Exercise the host-side wire codec and relay generation table before packaging
# an experimental native core. This is not an Android device stress test.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 \
  go test -race -count=1 -v ./common/androidcli/flowmeta )

# Build the embedded network observer.
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
test -n "$SDK" || { echo "Android SDK missing" >&2; exit 1; }
ANDROID_JAR="$(find "$SDK/platforms" -name android.jar -type f | sort -V | tail -n 1)"
D8="$(find "$SDK/build-tools" -name d8 -type f | sort -V | tail -n 1)"
test -f "$ANDROID_JAR" && test -x "$D8" || { echo "Android platform or D8 missing" >&2; exit 1; }
DNS_STAGE="$(mktemp -d)"
trap 'rm -rf "$DNS_STAGE"' EXIT
mkdir -p "$DNS_STAGE/classes" "$DNS_STAGE/dex"
javac --release 8 -classpath "$ANDROID_JAR" -d "$DNS_STAGE/classes" "$ROOT/buildScript/lib/core/systemdns/SystemDnsHelper.java"
"$D8" --release --min-api 26 --lib "$ANDROID_JAR" --output "$DNS_STAGE/dex" $(find "$DNS_STAGE/classes" -name '*.class')
test -f "$DNS_STAGE/dex/classes.dex" && test "$(find "$DNS_STAGE/dex" -name '*.dex' | wc -l)" = 1
cp "$DNS_STAGE/dex/classes.dex" "$SB/common/androidcli/manageddns/helper.dex"
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -v ./common/androidcli/manageddns ./dns/transport/local/systemconfig )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerManagedDNSCache' -v ./dns )

# ROOTCORE_ABIS="arm64-v8a" builds a single ABI (fast CI); empty = all
build() { # abi goarch cc-prefix [GOARM]
  local abi=$1 goarch=$2 cc=$3 goarm=$4
  if [ -n "$ROOTCORE_ABIS" ] && [[ " $ROOTCORE_ABIS " != *" $abi "* ]]; then return; fi
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  ( cd "$SB" && \
    CGO_ENABLED=1 GOOS=android GOARCH=$goarch GOARM=$goarm \
    CC="$TOOLCHAIN/${cc}${API}-clang" \
    go build -trimpath -buildvcs=false -tags "$ANDROID_TAGS" \
      -ldflags "-s -w -buildid= -X github.com/sagernet/sing-box/constant.Version=${SING_BOX_TAG#v}" \
      -o "$ROOT/app/src/main/jniLibs/$abi/libsingbox.so" ./cmd/sing-box )
}

build arm64-v8a  arm64 aarch64-linux-android
build armeabi-v7a arm  armv7a-linux-androideabi 7
build x86_64     amd64 x86_64-linux-android
 -v github.com/sagernet/sing-tun )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFigger(FirefoxFingerprint|RealityHybridOffer|RealityHybridRequiredRejectsUnsupportedFingerprint|RealityMldsa65)$' -v ./common/tls )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerVlessRecordBounds$' -v ./protocol/vless/encryption )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerXHTTPAutoMode$' -v ./transport/v2rayxhttp )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^(TestNieFigger(NetworkPauseRecovery|PlatformMonitorNoPause)|TestDisconnectedTCPHalfClose)$' -v ./route )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerRootDial' -v ./common/dialer )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerRootBind' -v ./protocol/wireguard )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerAndroidNetworkRefresh' -v ./adapter )

# Test the actual selected WireGuard dependency, including byte order and packet offset.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerReserved' -v github.com/sagernet/wireguard-go/internal/nfreserved )

# Verify the core's JSON decoder accepts the Android byte array.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -tags "$TAGS" -run '^TestNieFiggerReservedJSON$' -v ./option )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -v ./common/chainstats )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerChainRoutedCounters$' -v ./common/trafficcontrol )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerChainClientBindCounters$' -v ./transport/wireguard )
# Compile the real CPS parser and builders without unrelated stale upstream device tests.
( cd "$SB/../wireguard-nf" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -count=1 -run '^TestNieFiggerCPS' -v device/obf*.go device/nf_cps_test.go )
( cd "$SB/../wireguard-nf" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -run '^TestNieFigger(HandshakeDetector|Recovery)' -v device/nf_handshake_detector.go device/nf_handshake_detector_test.go device/nf_handshake_recovery_policy.go device/nf_handshake_recovery_test.go )
( cd "$SB/../wireguard-nf" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=100 -run '^TestNieFiggerTimerPause' -v device/nf_timer_pause.go device/nf_timer_pause_test.go )

# Exercise the host-side wire codec and relay generation table before packaging
# an experimental native core. This is not an Android device stress test.
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 \
  go test -race -count=1 -v ./common/androidcli/flowmeta )

# Build the embedded network observer.
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
test -n "$SDK" || { echo "Android SDK missing" >&2; exit 1; }
ANDROID_JAR="$(find "$SDK/platforms" -name android.jar -type f | sort -V | tail -n 1)"
D8="$(find "$SDK/build-tools" -name d8 -type f | sort -V | tail -n 1)"
test -f "$ANDROID_JAR" && test -x "$D8" || { echo "Android platform or D8 missing" >&2; exit 1; }
DNS_STAGE="$(mktemp -d)"
trap 'rm -rf "$DNS_STAGE"' EXIT
mkdir -p "$DNS_STAGE/classes" "$DNS_STAGE/dex"
javac --release 8 -classpath "$ANDROID_JAR" -d "$DNS_STAGE/classes" "$ROOT/buildScript/lib/core/systemdns/SystemDnsHelper.java"
"$D8" --release --min-api 26 --lib "$ANDROID_JAR" --output "$DNS_STAGE/dex" $(find "$DNS_STAGE/classes" -name '*.class')
test -f "$DNS_STAGE/dex/classes.dex" && test "$(find "$DNS_STAGE/dex" -name '*.dex' | wc -l)" = 1
cp "$DNS_STAGE/dex/classes.dex" "$SB/common/androidcli/manageddns/helper.dex"
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -v ./common/androidcli/manageddns ./dns/transport/local/systemconfig )
( cd "$SB" && GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=1 go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerManagedDNSCache' -v ./dns )

# ROOTCORE_ABIS="arm64-v8a" builds a single ABI (fast CI); empty = all
build() { # abi goarch cc-prefix [GOARM]
  local abi=$1 goarch=$2 cc=$3 goarm=$4
  if [ -n "$ROOTCORE_ABIS" ] && [[ " $ROOTCORE_ABIS " != *" $abi "* ]]; then return; fi
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  ( cd "$SB" && \
    CGO_ENABLED=1 GOOS=android GOARCH=$goarch GOARM=$goarm \
    CC="$TOOLCHAIN/${cc}${API}-clang" \
    go build -trimpath -buildvcs=false -tags "$ANDROID_TAGS" \
      -ldflags "-s -w -buildid= -X github.com/sagernet/sing-box/constant.Version=${SING_BOX_TAG#v}" \
      -o "$ROOT/app/src/main/jniLibs/$abi/libsingbox.so" ./cmd/sing-box )
}

build arm64-v8a  arm64 aarch64-linux-android
build armeabi-v7a arm  armv7a-linux-androideabi 7
build x86_64     amd64 x86_64-linux-android
