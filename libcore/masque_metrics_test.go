// SPDX-License-Identifier: GPL-3.0-or-later
package libcore

import (
	"github.com/sagernet/sing-box/adapter"
	"testing"
)

func TestSessionMetrics(t *testing.T) {
	d := adapter.NFMasqueSessionDiagnostics{Version: 2, State: "session_published", SessionID: 42, HTTPMajor: 2, AttemptHTTP: 3, ConnectStatus: 200, LastError: "sensitive"}
	d.Timings.TCPNS = 11
	if got := sessionMetrics(d, 12, 13); got != "2,2,0,11,0,0,0,0,0,0,0,0,0,12,13" {
		t.Fatal("unexpected numeric allowlist")
	}
	for _, test := range []func(*adapter.NFMasqueSessionDiagnostics){
		func(d *adapter.NFMasqueSessionDiagnostics) { d.State = "closed" },
		func(d *adapter.NFMasqueSessionDiagnostics) { d.Version = 3 },
		func(d *adapter.NFMasqueSessionDiagnostics) { d.ConnectStatus = 204 },
		func(d *adapter.NFMasqueSessionDiagnostics) { d.HTTPMajor = 1 },
		func(d *adapter.NFMasqueSessionDiagnostics) { d.SessionID = 0 },
	} {
		bad := d
		test(&bad)
		if sessionMetrics(bad, 12, 13) != "" {
			t.Fatal("unexpected metrics")
		}
	}
}
