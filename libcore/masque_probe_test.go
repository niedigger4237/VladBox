package libcore

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/sagernet/sing-box/adapter"
)

type observedSession struct {
	d adapter.NFMasqueSessionDiagnostics
}

func (s observedSession) NFMasqueSessionDiagnostics() adapter.NFMasqueSessionDiagnostics { return s.d }

type probeResponse func(*http.Request) (*http.Response, error)

func (f probeResponse) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestIsolatedMasqueAdmission(t *testing.T) {
	if _, err := (*BoxInstance)(nil).ProbeMasque(); err == nil {
		t.Fatal("missing instance admitted")
	}
	for _, tc := range []struct {
		status  int
		session int64
		connect int32
		ok      bool
	}{
		{204, 1, 200, true}, {200, 1, 200, false}, {302, 1, 200, false}, {204, 2, 200, false}, {204, 0, 200, false}, {204, 1, 204, false},
	} {
		calls := 0
		c := &http.Client{Transport: probeResponse(func(r *http.Request) (*http.Response, error) {
			calls++
			if r.URL.Scheme != "https" || r.URL.Host != "www.gstatic.com" || r.URL.Path != "/generate_204" {
				t.Fatal("unexpected redirect")
			}
			return &http.Response{StatusCode: tc.status, Header: http.Header{"Location": {"https://unused.invalid"}}, Body: io.NopCloser(strings.NewReader("")), Request: r}, nil
		})}
		owner := observedSession{adapter.NFMasqueSessionDiagnostics{Version: 2, State: "session_published", SessionID: tc.session, ConnectStatus: tc.connect, HTTPMajor: 3}}
		wire, err := verifyMasqueProbe(context.Background(), c, owner)
		if calls != 1 || (err == nil) != tc.ok || strings.Contains(wire, "|2,3,") != tc.ok {
			t.Fatal(tc, calls, err)
		}
	}
}
