#!/bin/bash
set -e

if [ "${NF_HOST_REGRESSION:-0}" != 1 ]; then
  source "buildScript/init/env.sh"
fi
ENV_NB4A=1
source "buildScript/lib/core/get_source_env.sh"
ROOT="$(pwd)"
PATCH_DIR="$ROOT/buildScript/lib/core/patches"
pushd ..

####  sing-box-extended + NekoBox patches

if [ ! -d "sing-box/.git" ]; then
  rm -rf sing-box
  git clone --no-checkout "$SING_BOX_REPO" sing-box
fi
pushd sing-box
git reset -q --hard
git clean -qfd
git checkout -q "$SING_BOX_COMMIT"
# the tag must still point to the commit we audited
[ "$(git rev-parse "$SING_BOX_TAG^{commit}")" = "$SING_BOX_COMMIT" ] || {
  echo "ERROR: tag $SING_BOX_TAG no longer points to $SING_BOX_COMMIT" >&2
  exit 1
}
for p in "$PATCH_DIR"/*.patch; do
  echo ">> apply $(basename "$p")"
  git apply --whitespace=nowarn "$p"
done

# Patch the exact WireGuard-go dependency selected by upstream go.mod.
# Verify the published module checksum and leave the module cache untouched.
WG_MODULE=github.com/shtorm-7/wireguard-go
WG_VERSION=v0.0.8-extended-1.6.2
grep -Fx "replace github.com/sagernet/wireguard-go => $WG_MODULE $WG_VERSION" go.mod >/dev/null
grep -Fx "$WG_MODULE $WG_VERSION h1:C/mw74RjTzE/sCRP+WvSFMDcMwhTSU729GunME9wnTk=" go.sum >/dev/null
go mod download "$WG_MODULE@$WG_VERSION"
WG_CACHE="$(go env GOMODCACHE)/$WG_MODULE@$WG_VERSION"
if [ -d ../wireguard-nf ]; then
  chmod -R u+w ../wireguard-nf
  rm -rf ../wireguard-nf
fi
mkdir ../wireguard-nf
cp -a "$WG_CACHE/." ../wireguard-nf/
chmod -R u+w ../wireguard-nf
(
  cd ../wireguard-nf
  for p in "$ROOT"/buildScript/lib/core/wireguard-patches/*.patch; do
    git apply --check "$p"
    git apply "$p"
  done
)
go mod edit -replace=github.com/sagernet/wireguard-go=../wireguard-nf

# Android policy routing events: patch the exact upstream sing-tun module,
# never the shared Go module cache. Both core builds use this verified copy.
TUN_MODULE=github.com/sagernet/sing-tun
TUN_VERSION=v0.9.7-0.20261009020158-bca4bf029237
test "$(go list -m -f '{{.Version}}' "$TUN_MODULE")" = "$TUN_VERSION"
grep -Fx "$TUN_MODULE $TUN_VERSION h1:B9tUcRf1FAatPyzN8sKEvIHMvKNkFMBZikeIOL4gqtQ=" go.sum >/dev/null
go mod download "$TUN_MODULE@$TUN_VERSION"
TUN_CACHE="$(go env GOMODCACHE)/$TUN_MODULE@$TUN_VERSION"
if [ -d ../sing-tun-nf ]; then
  chmod -R u+w ../sing-tun-nf
  rm -rf ../sing-tun-nf
fi
mkdir ../sing-tun-nf
cp -a "$TUN_CACHE/." ../sing-tun-nf/
chmod -R u+w ../sing-tun-nf
(
  cd ../sing-tun-nf
  for p in "$ROOT"/buildScript/lib/core/sing-tun-patches/*.patch; do
    git apply --check "$p"
    git apply "$p"
  done
)
go mod edit -replace=github.com/sagernet/sing-tun=../sing-tun-nf
popd

####  MetaCubeX uTLS upstream (Firefox 148, Safari 26.3)
# Keep the existing local directory name for libcore and ROOT build compatibility.
if [ ! -d "utls-lx/.git" ]; then
  git clone --no-checkout "$UTLS_REPO" utls-lx
else
  git -C utls-lx remote set-url origin "$UTLS_REPO"
fi
if ! git -C utls-lx cat-file -e "$UTLS_COMMIT^{commit}" 2>/dev/null; then
  git -C utls-lx fetch --no-tags origin "$UTLS_COMMIT"
fi
git -C utls-lx checkout --detach "$UTLS_COMMIT"
[ "$(git -C utls-lx rev-parse HEAD)" = "$UTLS_COMMIT" ]
# libcore sync sets its own relative replacement path.
(cd sing-box && go mod edit -replace=github.com/metacubex/utls=../utls-lx)
# Verify the production fingerprint resolver during ROOT validation.
cp "$ROOT/libcore/testdata/firefox_mapping_test.go" sing-box/common/tls/niefigger_firefox_mapping_test.go
cp "$ROOT/libcore/testdata/reality_hybrid_test.go" sing-box/common/tls/niefigger_reality_hybrid_test.go
cp "$ROOT/libcore/testdata/reality_mldsa_test.go" sing-box/common/tls/niefigger_reality_mldsa_test.go
cp "$ROOT/libcore/testdata/vless_record_test.go" sing-box/protocol/vless/encryption/niefigger_record_test.go
cp "$ROOT/libcore/testdata/xhttp_auto_test.go" sing-box/transport/v2rayxhttp/niefigger_auto_test.go
cp "$ROOT/libcore/testdata/network_pause_test.go" sing-box/route/niefigger_network_pause_test.go

if [ "${NF_HOST_REGRESSION:-0}" = 1 ]; then
  popd
  exit 0
fi

####  libneko

if [ ! -d "libneko" ]; then
  git clone --no-checkout https://github.com/MatsuriDayo/libneko.git
fi
pushd libneko
git checkout -q "$COMMIT_LIBNEKO"
popd

popd
