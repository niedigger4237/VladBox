"""Create synthetic ephemeral clients for the same three peers as the NF HD3 AVD."""
import base64
import json
import pathlib
import subprocess
import sys

assets = pathlib.Path(sys.argv[1])
fixture = assets.parent / "fixture"
for i, client in enumerate(json.loads(fixture.read_bytes())):
    private = subprocess.check_output(["openssl", "ecparam", "-name", "prime256v1", "-genkey",
                                       "-noout", "-outform", "DER"])
    cfg = {
        "log": {"level": "info"},
        "inbounds": [{"type": "tun", "tag": "tun-in", "address": ["10.90.0.1/28"],
                      "stack": "gvisor", "mtu": 1408, "endpoint_independent_nat": True}],
        "outbounds": [{"type": "masque", "tag": "warp-outer", "address": "10.0.2.2",
                       "port": client["Port"], "use_http2": client["H2"],
                       "nf_managed_client": True, "nf_idle_suspend": "1s", "nf_idle_teardown": "1s",
                       "tls": {"server_name": "localhost", "insecure": False},
                       "credentials": {"private_key": base64.b64encode(private).decode(),
                                       "public_key": client["Pin"], "ipv4": "192.0.2.2/32"}}],
        "endpoints": [{"type": "wireguard", "tag": "proxy", "private_key": client["Key"],
                       "address": ["10.80.0.1/32"], "mtu": 1408,
                       "peers": [{"address": "10.0.2.2", "port": client["Peer"],
                                  "public_key": client["Public"], "allowed_ips": ["0.0.0.0/0"]}],
                       "nf_handshake_detour": {"helper": "warp-outer", "on_failure": "stop",
                                               "probe_dns": "10.80.0.2", "timeout": "15s"}}],
        "route": {"final": "proxy", "auto_detect_interface": True,
                  "rules": [{"port": [53], "action": "hijack-dns"}]},
        "dns": {"final": "proton-dns-1", "servers": [{"type": "udp", "tag": "proton-dns-1",
                "server": "10.80.0.2", "server_port": 53, "detour": "proxy"}]},
    }
    (assets / f"profile{i}").write_text(json.dumps(cfg))
    # Construct (never start) the exact two HD5 graph shapes in the Preview
    # AAR. TEST-NET addresses and synthetic credentials only.
    if i in (0, 1):
        main = cfg["outbounds"][0]
        main.update(tag="proxy", address="192.0.2.10", use_http2=False,
                    nf_masque_handshake_detour=dict(helper="hd5-helper",
                        h2_address="192.0.2.11", h2_port=443, early=bool(i), warmup=False))
        if i == 0:
            helper = cfg.pop("endpoints")[0]
            secret = subprocess.check_output(["openssl", "ecparam", "-name", "prime256v1",
                                              "-genkey", "-noout", "-outform", "DER"])
            helper = dict(type="masque", tag="hd5-helper", address="192.0.2.12", port=443,
                          use_http2=True, credentials=dict(main["credentials"],
                          private_key=base64.b64encode(secret).decode()))
            cfg["outbounds"].append(helper)
        else:
            helper = cfg["endpoints"][0]
            helper.pop("nf_handshake_detour")
            helper["tag"] = "hd5-helper"
            helper["peers"][0]["address"] = "192.0.2.13"
        cfg["dns"] = dict(final="hd5-dns", servers=[dict(type="udp", tag="hd5-dns",
                          server="1.1.1.1", server_port=53, detour="proxy")])
        (assets / f"hd5-{i}").write_text(json.dumps(cfg))
