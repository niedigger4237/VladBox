#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
export GOTOOLCHAIN=local GOWORK=off
# Generated ABI is checked by Preview on the current build. Keep this mode
# available for explicit artifact verification, without requiring an old APK.
if [ "${1:-}" != "--host-only" ]; then
  ARTIFACT="${1:?path to extracted native-naive-arm64 artifact}"
  mapfile -t aars < <(find "$ARTIFACT" -name libcore.aar -type f)
  mapfile -t roots < <(find "$ARTIFACT" -name nf-root-build-info.txt -type f)
  mapfile -t embedded < <(find "$ARTIFACT" -name nf-embedded-build-info.txt -type f)
  test "${#aars[@]}" -eq 1 && test "${#roots[@]}" -eq 1 && test "${#embedded[@]}" -eq 1
  grep -Fx "source=$NF_CORE_COMMIT" "${roots[0]}"
  grep -Fx "source=$NF_CORE_COMMIT" "${embedded[0]}"
  STAGE="$(mktemp -d)"
  trap 'rm -rf "$STAGE"' EXIT
  unzip -p "${aars[0]}" classes.jar > "$STAGE/classes.jar"
  test -s "$STAGE/classes.jar"
  javac -classpath "$STAGE/classes.jar" -d "$STAGE" "$ROOT/buildScript/test/NfCoreApiContract.java"
  echo "Generated AAR Java service, DNS and platform ABI verified"
fi

# Exercise actual server-side API behavior and the selected bridge dependencies.
TAGS=with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0
(
  cd "$NF_CORE_SOURCE/sing-box"
  go test -race -count=1 -tags "$TAGS" -run '^TestNFPatchZZ(ClashTraffic|RootPower|UnderlayHint|PeerReader)' -v ./experimental/clashapi ./common/trafficcontrol ./common/chainstats ./transport/wireguard
  go test -race -count=1 -tags "$TAGS" -run '^TestNFPatchZZRecoveryActivation|^TestNFPatch0021' -v ./protocol/wireguard ./transport/wireguard ./adapter
  # Historical chain patches: exercise actual TCP/UDP/flow attribution, registry and native WG ownership.
  go test -race -count=1 -tags "$TAGS" -run '^TestNFPatch00(23|24|25)|^TestNFPatchZZPeerReader' -v ./common/chainstats ./common/trafficcontrol ./protocol/wireguard ./transport/wireguard ./option
  go test -race -count=1 -tags "$TAGS" -v ./common/androidcli/manageddns ./dns/transport/local/systemconfig
  # Test-only file: never modify the pinned production sources or leave it behind.
  contract=dns/nf_app_client_contract_test.go
  test ! -e "$contract"
  fake_contract=dns/transport/fakeip/nf_app_fakeip_contract_test.go
  hijack_contract=protocol/dns/nf_app_hijack_contract_test.go
  test ! -e "$fake_contract" && test ! -e "$hijack_contract"
  route_contract=route/nf_app_selector_contract_test.go
  test ! -e "$route_contract"
  logical_contract=route/rule/nf_app_logical_contract_test.go
  test ! -e "$logical_contract"
  proxy_contract=option/nf_app_proxy_options_contract_test.go
  test ! -e "$proxy_contract"
  trap 'rm -f "$contract" "$fake_contract" "$hijack_contract" "$route_contract" "$logical_contract" "$proxy_contract"' EXIT
  cp "$ROOT/buildScript/test/nf_proxy_options_contract_test.go" "$proxy_contract"
  gofmt -w "$proxy_contract"
  cp "$ROOT/buildScript/test/nf_route_logical_contract_test.go" "$logical_contract"
  gofmt -w "$logical_contract"
  cp "$ROOT/buildScript/test/nf_route_selector_contract_test.go" "$route_contract"
  gofmt -w "$route_contract"
  cp "$ROOT/buildScript/test/nf_dns_fakeip_contract_test.go" "$fake_contract"
  cp "$ROOT/buildScript/test/nf_dns_hijack_contract_test.go" "$hijack_contract"
  gofmt -w "$fake_contract" "$hijack_contract"
  cp "$ROOT/buildScript/test/nf_dns_client_contract_test.go" "$contract"
  gofmt -w "$contract"
  # Exercise the pinned core's real DNS router, option decoder, response
  # filters and managed network cache, not just the Java API signatures.
  go test -race -count=1 -tags "$TAGS" -run '^Test(DNS|NFPatch0017ManagedDNSCache)' -v ./dns ./option ./route/rule ./dns/transport/fakeip ./protocol/dns
  go test -race -count=1 -tags "$TAGS" -run '^Test(NFAppRoute|NestedGroupsInterrupt)' -v ./route ./common/interrupt
  # S10 recovery coordinator and graph regressions on the same pinned core.
  go test -race -count=1 -tags "$TAGS" -run '^TestNFRecovery(Graph|Reset)' -v ./adapter/outbound ./route
  # Native pause ownership, bounded rebind retry and monitor cancellation.
  go test -race -count=1 -tags "$TAGS" -run '^TestNFPatch(0003|0019)' -v ./route ./common/dialer
  go test -race -count=1 -tags "$TAGS" -run '^TestNieFiggerInterfaceCheck' -v github.com/sagernet/sing-tun
  go test -race -count=1 -tags "$TAGS" -run '^TestNFPatchZZRecoveryPower' -v ./protocol/wireguard
  # Validate actual December SRS binary compatibility, update publication and Android TUN route sets.
  go test -race -count=1 -tags "$TAGS" -v ./common/srs ./route/rule ./protocol/tun
  # Private ROOT helper metadata path, including relay lifetime and framing.
  go test -race -count=1 -tags "$TAGS" -v ./common/androidcli/flowmeta
  # Test the actual WireGuard dependency through the same module graph as sing-box.
  # No separate CLI/APK build or network namespace setup is required.
  go test -race -count=1 -tags "$TAGS" -v ./protocol/wireguard ./transport/wireguard
  go test -race -count=1 -tags "$TAGS" -run '^Test(NieFigger|EndpointResolver|CalculatePadding|RandomPadding|DeterminePacketType|HeaderProtection|KeepaliveLength|DataPacketNever)' -v github.com/sagernet/wireguard-go/device
  go test -race -count=1 -tags "$TAGS" -v github.com/sagernet/wireguard-go/internal/nfreserved
  # Reality ClientHello and authentication contracts, VLESS record validation.
  go test -race -count=1 -tags "$TAGS" -run '^Test(NFPatch001[123]|UTLSClient)' -v ./common/tls ./protocol/vless/encryption
  # Compile the original December XHTTP package in the same regression graph; no patch injection.
  go test -race -count=1 -tags "$TAGS" -v ./transport/v2rayxhttp ./protocol/vless
  go test -race -count=1 -tags "$TAGS" -run '^TestNFApp(Proxy|Quic|NaiveSSH)Options$' -v ./option
  go test -race -count=1 -tags "$TAGS" -v ./protocol/ssh
  go test -race -count=1 -tags "$TAGS" -v ./protocol/hysteria ./protocol/hysteria2 ./protocol/tuic ./transport/v2rayquic
  go test -race -count=1 -tags "$TAGS" -v ./protocol/vmess ./protocol/trojan ./protocol/shadowsocks
)
