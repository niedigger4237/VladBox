#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
export GOTOOLCHAIN=local GOWORK=off
[ "$#" -eq 1 ] || exit 2
MODULE_DIR="$(cd "$1" && pwd -P)"
test "$(git -C "$NF_CORE_CHECKOUT" rev-parse HEAD)" = "$NF_CORE_COMMIT"
test -z "$(git -C "$NF_CORE_CHECKOUT" status --porcelain -- source)"
grep -Fx "utls=$UTLS_COMMIT" "$NF_CORE_SOURCE/PROVENANCE.txt"
cd "$MODULE_DIR"
for module in github.com/metacubex/utls github.com/sagernet/wireguard-go github.com/sagernet/sing-tun github.com/sagernet/cronet-go; do
  case "$module" in
    */utls) expected="$NF_CORE_SOURCE/utls-lx";;
    */wireguard-go) expected="$NF_CORE_SOURCE/wireguard-nf";;
    */sing-tun) expected="$NF_CORE_SOURCE/sing-tun-nf";;
    */cronet-go) expected="$NF_CORE_SOURCE/cronet-go-nf";;
  esac
  actual="$(go list -mod=readonly -m -f '{{if .Replace}}{{.Replace.Dir}}{{end}}' "$module")"
  test -n "$actual"
  test "$(realpath "$actual")" = "$(realpath "$expected")"
done
if [ "$MODULE_DIR" != "$(realpath "$NF_CORE_SOURCE/sing-box")" ]; then
  actual="$(go list -mod=readonly -m -f '{{if .Replace}}{{.Replace.Dir}}{{end}}' github.com/sagernet/sing-box)"
  test -n "$actual"
  test "$(realpath "$actual")" = "$(realpath "$NF_CORE_SOURCE/sing-box")"
fi
GOOS="$(go env GOHOSTOS)" GOARCH="$(go env GOHOSTARCH)" CGO_ENABLED=0 \
  go test -mod=readonly -count=1 -timeout=30s -v "$NF_CORE_SOURCE/support/testdata/firefox_wire_test.go"
