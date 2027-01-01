//go:build nf_hd3_vpn

package libcore

import (
	"regexp"
	"strings"
)

// Keep logcat independent of free-form log text, credentials and addresses.
// Export only the closed diagnostic suffix, omitting even the logger prefix.
var hd43Allowed = regexp.MustCompile(`\b(?:HD43 path=(?:HELPER|DIRECT) phase=(?:(?:HELPER|DIRECT[12])(?:_WAIT)?|FINISH) gen=\d{1,12} sent=\d{1,12} data=\d{1,12} recv=\d{1,12} wrong=\d{1,12} late=\d{1,12} input=\d{1,12} queued=\d{1,12} rejected=\d{1,12} accepted=\d{1,12} keep=\d{1,12} allow=\d{1,12} stack=\d{1,12} stack_err=\d{1,12} fault=(?:NONE|SESSION|(?:READ|WRITE)_(?:TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO)) close=(?:NONE|OK|TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO)|` +
	`HD5 stage=(?:HELPER_CONNECT|HELPER_READY|TEMPORARY_H2_READY|H3_HANDSHAKE|H3_AUTHENTICATED|H3_CONNECT_IP|WARMUP_BEGIN|WARMUP_COMPLETE|DIRECT_SOCKET_READY|DIRECT_SOCKET_FAILED|MIGRATION_BLOCKED|MIGRATION_BEGIN|ADD_PATH_FAILED|ADD_PATH_OK|DIRECT_RX_CONFIRMED|MIGRATION_CONFIRMED|BOOTSTRAP_PROBE_OK|DIRECT_PROBE_OK|PADDED_PROBE_OK|DATA_PLANE_VERIFIED|TEMPORARY_H2_RELEASED|TEMPORARY_H2_CLEANUP|RELEASE_FAILED|DIRECT_ACTIVE|RECONNECT|NETWORK_CHANGED|TIMEOUT|FAILED|CLOSED) ms=\d{1,16} total_ms=\d{1,16} attempt=[012] reason=(?:OK|SETUP|POLICY|TLS|REOPEN|RESET|DATA_LOSS|CANCELLED|H2_CONNECT|DIRECT_SOCKET|H3_HANDSHAKE|H3_CONNECT|H3_EARLY_CONNECT|WARMUP|PATH_UNAVAILABLE|UNDERLAY_CHANGED|SESSION_CLOSED|ABORTED|PEER_MIGRATION_DISABLED|ADD_PATH_ROLE|ADD_PATH_CLOSED|ADD_PATH_CANCELLED|ADD_PATH_TIMEOUT|ADD_PATH_DENIED|ADD_PATH_INIT|PATH_RESPONSE|SWITCH|DNS_BUILD|BOOTSTRAP_PROBE|DIRECT_PROBE|PADDED_PROBE|RELEASE) helper=(?:WAITING|CONNECTING|TCP|H2|RELEASED) main=(?:WAITING|RESET|QUIC|MOVED|VERIFIED|CLOSED) via_tx=\d{1,16} via_rx=\d{1,16} direct_tx=\d{1,16} direct_rx=\d{1,16} max_rx=\d{1,5}(?: disable_active_migration=(?:true|false|UNKNOWN) cid_limit=\d{1,20} max_udp=\d{1,19} max_dgram=\d{1,19} idle_ms=\d{1,16} version=\d{1,10} datagrams=(?:true|false)(?: preferred_address=(?:true|false|UNKNOWN))?| socket=(?:CONNECTED|CLOSED|UNBOUND|WRONG_PEER) network=(?:STABLE|CHANGED|HOST))?(?: transport=(?:NEW|WARM|READY|INIT_FAILED))?|` +
	`HD43 dns=(?:HELPER|DIRECT[12]) op=(?:OPEN|DEADLINE|BUILD|WRITE|READ|VALIDATE) writes=[0-2] reads=[01] check=(?:NONE|FORMAT|HEADER|ID|TRUNCATED|RCODE|QUESTION|OK) io=(?:OK|TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO) context=(?:LIVE|CANCEL|DEADLINE) ms=\d{1,8}|` +
	`HD43 masque=CLIENT ok=(?:true|false) pending=\d{1,8} ms=\d{1,8}|` +
	`HD3 stage=(?:WARP_CONNECT|WG_HANDSHAKE|WG_AUTHENTICATED|DIRECT_PROBE|SESSION_CONFIRMED|HELPER_SOCKET_RELEASED|MASQUE_TEARDOWN|DIRECT_ACTIVE|FAILED|CANCELLED|TIMEOUT|REKEY|NETWORK_CHANGED|CLOSED) stage_ms=\d{1,16}(?: total_ms=\d{1,16})?|` +
	`MASQUE H[23] (?:attempt|CONNECT status=\d{3}|setup completed after \d{1,6}(?:\.\d{1,3})?m?s)|` +
	`AWG handshake: (?:sending initiation|authenticated response received|session established|session expired)|WireGuard client bind: authenticated session (?:established|expired)|MASQUE H[23] setup failed after \d{1,6}(?:\.\d{1,3})?m?s stage=(?:tcp|udp|tls|quic|http_init|connect_ip|ready) error=(?:http_rejected|cancelled|timeout|refused|unreachable|tls|closed|failed)|(?:received handshake response|sending handshake initiation|handshake did not complete|device closed|receiving keepalive packet))$`)

func hd43Event(line string) string {
	if !strings.Contains(line, "HD5 stage=") && !strings.Contains(line, "HD43 ") && !strings.Contains(line, "HD3 stage=") && !strings.Contains(line, "MASQUE H") && !strings.Contains(line, "handshake") && !strings.Contains(line, "WireGuard client bind:") && !strings.Contains(line, "device closed") && !strings.Contains(line, "keepalive packet") {
		return ""
	}
	line = strings.TrimSuffix(line, "\n")
	if len(line) > 1024 || strings.ContainsAny(line, "\r\n\x00") {
		return ""
	}
	return hd43Allowed.FindString(line)
}
