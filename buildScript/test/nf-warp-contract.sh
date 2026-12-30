#!/usr/bin/env bash
# Use the same immutable module graph and feature tags as embedded NF Core.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
core="${NF_WARP_CHECKOUT:-$NF_CORE_CHECKOUT}"
test "$(git -C "$core" rev-parse HEAD)" = "$NF_CORE_COMMIT"
test -z "$(git -C "$core" status --porcelain)"
export NF_WARP_FIXTURES="$(realpath "${NF_WARP_FIXTURES:?missing JVM-generated fixture directory}")"
export GOTOOLCHAIN=local GOWORK=off
cd "$core/source/sing-box"
tags=with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0,with_masque
bin="$(mktemp)"
trap 'rm -f "$bin"' EXIT
go build -mod=readonly -tags "$tags" -ldflags=-checklinkname=0 -o "$bin" ./cmd/sing-box
for name in adaptive-{1..16} manual-sip plain awg1 masque-H2-{0..5} masque-H3-0 masque-AUTO-0 hd3-H2 hd3-H3 hd41-H2 hd41-H3; do
    # Never dump even a synthetic configuration to the job log.
    if ! "$bin" check -c "$NF_WARP_FIXTURES/$name.json" >/dev/null 2>&1; then
        echo "NF Core rejected or missing fixture $name" >&2
        exit 1
    fi
    echo "NF Core accepted $name"
done
go test -mod=readonly -tags "$tags" -ldflags=-checklinkname=0 -count=1 -timeout=2m -v \
    -run 'TestNFMasque(H[23]LocalConnectIP|Auto)' ./transport/masque ./protocol/masque
go test -mod=readonly -tags "$tags" -ldflags=-checklinkname=0 -count=1 -timeout=2m -v \
    "$ROOT/buildScript/test/nf_warp_tunnel_test.go"
