"""S15 cross-repository regression gate. No keys or network traffic."""
from pathlib import Path
import re
import subprocess
import sys

hub = Path(__file__).resolve().parents[2]
core = Path(sys.argv[1]).resolve()
pin_text = (hub / "buildScript/lib/core/get_source_env.sh").read_text()
pin = re.search(r'^export NF_CORE_COMMIT="([0-9a-f]{40})"$', pin_text, re.M)
assert pin, "Missing immutable NF Core pin"
assert subprocess.check_output(["git", "-C", str(core), "rev-parse", "HEAD"], text=True).strip() == pin[1], "Core checkout does not match build pin"
transport = (core / "source/sing-box/transport/wireguard/nf_proton_tcp_transport.go").read_text()
assert re.search(r'TransportProtonTCPByeDPI\s*=\s*"proton_tcp_byedpi"', transport), "Pinned core lacks S14 transport"
assert re.search(r'case[^:\n]*TransportProtonTCPByeDPI[^:\n]*:', transport), "Pinned core rejects S14 transport"
endpoint = (core / "source/sing-box/protocol/wireguard/endpoint.go").read_text()
assert "ProtonTCPByeDPIStrategy: options.ProtonTCPByeDPIStrategy" in endpoint
wg = hub / "app/src/main/java/com/niefigger/hub/fmt/wireguard"
bean = (wg / "WireGuardBean.java").read_text()
assert 'version >= 13 ? input.readString() : ""' in bean
assert "proton_tcp_byedpi_strategy = bean.wgTcpByeDpiStrategy" in (wg / "WireGuardFmt.kt").read_text()
assert "proton_tcp_byedpi" in (wg / "WireGuardTransport.kt").read_text()
print("S15 transport compatibility: PASS")
