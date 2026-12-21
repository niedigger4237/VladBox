#!/bin/bash
# Embedded VPN must use the same module graph as the standalone ROOT core.
set -euo pipefail
cd "$(dirname "$0")"
source ../buildScript/lib/core/get_source_env.sh
export GOTOOLCHAIN=local GOWORK=off
SB="$NF_CORE_SOURCE/sing-box"
test "$(git -C "$NF_CORE_CHECKOUT" rev-parse HEAD)" = "$NF_CORE_COMMIT"
test "$(git -C "$NF_LIBNEKO_CHECKOUT" rev-parse HEAD)" = "$COMMIT_LIBNEKO"
cp "$SB/go.mod" go.mod
cp "$SB/go.sum" go.sum
go mod edit -module libcore
go mod edit \
  -require=github.com/sagernet/sing-box@v1.0.0 -replace=github.com/sagernet/sing-box="$SB" \
  -require=github.com/matsuridayo/libneko@v1.0.0 -replace=github.com/matsuridayo/libneko="$NF_LIBNEKO_CHECKOUT" \
  -require=github.com/ulikunitz/xz@v0.5.15 \
  -require=golang.org/x/mobile@v0.0.0-20231108233038-35478a0c49da
go mod edit -replace=github.com/metacubex/utls="$NF_CORE_SOURCE/utls-lx"
go mod edit -replace=github.com/sagernet/wireguard-go="$NF_CORE_SOURCE/wireguard-nf"
go mod edit -replace=github.com/sagernet/sing-tun="$NF_CORE_SOURCE/sing-tun-nf"
go mod edit -replace=github.com/sagernet/cronet-go="$NF_CORE_SOURCE/cronet-go-nf"
go mod tidy
bash ./verify_utls.sh "$PWD"
