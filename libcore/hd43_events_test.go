//go:build nf_hd3_vpn

package libcore

import "testing"

func TestHD43DiagnosticProjection(t *testing.T) {
	for _, event := range []string{
		"HD5 stage=DIRECT_ACTIVE ms=3 total_ms=500 attempt=1 reason=OK helper=RELEASED main=VERIFIED via_tx=17 via_rx=10 direct_tx=11 direct_rx=8 max_rx=1200",
		"HD5 stage=H3_AUTHENTICATED ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 disable_active_migration=true cid_limit=8 max_udp=1452 max_dgram=65535 idle_ms=30000 version=1 datagrams=true",
		"HD5 stage=H3_AUTHENTICATED ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 disable_active_migration=true cid_limit=8 max_udp=1452 max_dgram=65535 idle_ms=30000 version=1 datagrams=true preferred_address=false",
		"HD5 stage=MIGRATION_BLOCKED ms=0 total_ms=100 attempt=1 reason=PEER_MIGRATION_DISABLED helper=H2 main=QUIC via_tx=7 via_rx=5 direct_tx=0 direct_rx=0 max_rx=0",
		"HD5 stage=MIGRATION_BEGIN ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 socket=CONNECTED network=STABLE transport=NEW",
		"HD5 stage=ADD_PATH_FAILED ms=0 total_ms=100 attempt=1 reason=PEER_MIGRATION_DISABLED helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 transport=NEW",
		"HD5 stage=TEMPORARY_H2_CLEANUP ms=0 total_ms=100 attempt=1 reason=ABORTED helper=RELEASED main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0",
		"HD5 stage=ADD_PATH_OK ms=0 total_ms=100 attempt=1 reason=OK helper=H2 main=QUIC via_tx=15 via_rx=19 direct_tx=0 direct_rx=0 max_rx=0 transport=READY",
		"HD43 path=DIRECT phase=FINISH gen=1 sent=2 data=2 recv=2 wrong=0 late=0 input=2 queued=2 rejected=0 accepted=2 keep=0 allow=2 stack=2 stack_err=0 fault=NONE close=NONE",
		"HD43 dns=DIRECT1 op=READ writes=2 reads=0 check=NONE io=EOF context=DEADLINE ms=14683",
		"HD43 masque=CLIENT ok=true pending=0 ms=3",
		"HD3 stage=WG_AUTHENTICATED stage_ms=225 total_ms=225",
		"MASQUE H2 setup failed after 2ms stage=tcp error=failed",
		"AWG handshake: session established", "WireGuard client bind: authenticated session established",
		"MASQUE H2 CONNECT status=200", "received handshake response",
	} {
		if hd43Event("filtered prefix "+event+"\n") != event {
			t.Fatal("missing event")
		}
		for _, invalid := range []string{event + " preferred_address=192.0.2.1", event + " endpoint", event + "\n" + event, "\x00" + event} {
			if hd43Event(invalid) != "" {
				t.Fatal("untrusted event")
			}
		}
	}
	for _, line := range []string{"HD43 dns=OTHER", "HD3 stage=CONFIG stage_ms=0", "HD43 masque=CLIENT ok=unknown pending=1 ms=0", "private key", "direct proof 1: EOF"} {
		if hd43Event(line) != "" {
			t.Fatal("unexpected free text")
		}
	}
}
