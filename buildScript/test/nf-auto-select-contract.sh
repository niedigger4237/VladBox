#!/usr/bin/env bash
# Run from the immutable module graph used by ROOT and gomobile.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
test "$(git -C "$NF_CORE_CHECKOUT" rev-parse HEAD)" = "$NF_CORE_COMMIT"
: "${NF_AUTO_SELECT_FIXTURES:?missing JVM-generated fixture directory}"
export NF_AUTO_SELECT_FIXTURES="$(realpath "$NF_AUTO_SELECT_FIXTURES")"
export GOTOOLCHAIN=local GOWORK=off
cd "$NF_CORE_SOURCE/sing-box"
TAGS=with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0
go test -race -count=1 -mod=readonly -tags "$TAGS" -ldflags=-checklinkname=0 -timeout=3m -v \
    "$ROOT/buildScript/test/nf_auto_select_contract_test.go"
