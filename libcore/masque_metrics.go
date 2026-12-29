package libcore

import (
	"strconv"

	"github.com/sagernet/sing-box/adapter"
)

// MasqueMetrics reads only the named outbound of this instance. This method
// never starts a session or returns user-provided text.
func (b *BoxInstance) MasqueMetrics(tag string) string {
	b.access.Lock()
	defer b.access.Unlock()
	if tag == "" || b.state != 1 || b.Box == nil || b.ctx == nil || b.ctx.Err() != nil {
		return ""
	}
	if tag == "proxy" && b.selector != nil {
		selected := b.selector.Selected("tcp")
		if selected == nil {
			return ""
		}
		tag = selected.Tag()
		if tag == "" {
			return ""
		}
	}
	out, ok := b.Outbound().Outbound(tag)
	if !ok {
		return ""
	}
	provider, ok := out.(adapter.NFMasqueSessionDiagnosticsProvider)
	if !ok {
		return ""
	}
	return sessionMetrics(provider.NFMasqueSessionDiagnostics(), 0, 0)
}

// Numeric allowlist only. The probe and Hub use identical field order.
// Omit unavailable phases at the UI, never synthesize an observed duration.
func sessionMetrics(d adapter.NFMasqueSessionDiagnostics, dns, https int64) string {
	if d.Version != 2 || d.State != "session_published" || d.ConnectStatus != 200 || d.SessionID <= 0 || (d.HTTPMajor != 2 && d.HTTPMajor != 3) {
		return ""
	}
	t := d.Timings
	result := strconv.Itoa(int(d.HTTPMajor))
	for _, ns := range [...]int64{t.OuterNS, t.TCPNS, t.QUICNS, t.TLSNS, t.HTTPInitNS, t.ConnectIPNS, t.ReadyNS, t.AttemptNS, t.SetupNS, t.FirstWriteNS, t.FirstReadNS, dns, https} {
		if ns < 0 {
			return ""
		}
		result += "," + strconv.FormatInt(ns, 10)
	}
	return "2," + result
}
