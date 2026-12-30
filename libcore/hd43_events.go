//go:build nf_hd3_vpn

package libcore

import (
	"regexp"
	"strings"
)

// Keep logcat independent of free-form log text, credentials and addresses.
// Export only the closed diagnostic suffix, omitting even the logger prefix.
var hd43Allowed = regexp.MustCompile(`\b(?:HD43 path=(?:HELPER|DIRECT) phase=(?:(?:HELPER|DIRECT[12])(?:_WAIT)?|FINISH) gen=\d{1,12} sent=\d{1,12} data=\d{1,12} recv=\d{1,12} wrong=\d{1,12} late=\d{1,12} input=\d{1,12} queued=\d{1,12} rejected=\d{1,12} accepted=\d{1,12} keep=\d{1,12} allow=\d{1,12} stack=\d{1,12} stack_err=\d{1,12} fault=(?:NONE|SESSION|(?:READ|WRITE)_(?:TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO)) close=(?:NONE|OK|TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO)|` +
	`HD43 dns=(?:HELPER|DIRECT[12]) op=(?:OPEN|DEADLINE|BUILD|WRITE|READ|VALIDATE) writes=[0-2] reads=[01] check=(?:NONE|FORMAT|HEADER|ID|TRUNCATED|RCODE|QUESTION|OK) io=(?:OK|TIMEOUT|CANCEL|EOF|CLOSED|SHORT|IO) context=(?:LIVE|CANCEL|DEADLINE) ms=\d{1,8}|` +
	`HD43 masque=CLIENT ok=(?:true|false) pending=\d{1,8} ms=\d{1,8}|` +
	`HD3 stage=(?:WARP_CONNECT|WG_HANDSHAKE|WG_AUTHENTICATED|DIRECT_PROBE|SESSION_CONFIRMED|HELPER_SOCKET_RELEASED|MASQUE_TEARDOWN|DIRECT_ACTIVE|FAILED|CANCELLED|TIMEOUT|REKEY|NETWORK_CHANGED|CLOSED) stage_ms=\d{1,16}(?: total_ms=\d{1,16})?|` +
	`MASQUE H[23] (?:attempt|CONNECT status=\d{3}|setup completed after \d{1,6}(?:\.\d{1,3})?m?s)|` +
	`AWG handshake: (?:sending initiation|authenticated response received|session established|session expired)|WireGuard client bind: authenticated session (?:established|expired)|MASQUE H[23] setup failed after \d{1,6}(?:\.\d{1,3})?m?s stage=(?:tcp|udp|tls|quic|http_init|connect_ip|ready) error=(?:http_rejected|cancelled|timeout|refused|unreachable|tls|closed|failed)|(?:received handshake response|sending handshake initiation|handshake did not complete|device closed|receiving keepalive packet))$`)

func hd43Event(line string) string {
	if !strings.Contains(line, "HD43 ") && !strings.Contains(line, "HD3 stage=") && !strings.Contains(line, "MASQUE H") && !strings.Contains(line, "handshake") && !strings.Contains(line, "WireGuard client bind:") && !strings.Contains(line, "device closed") && !strings.Contains(line, "keepalive packet") {
		return ""
	}
	line = strings.TrimSuffix(line, "\n")
	if len(line) > 1024 || strings.ContainsAny(line, "\r\n\x00") {
		return ""
	}
	return hd43Allowed.FindString(line)
}
