package libcore

import (
	"testing"

	"github.com/sagernet/sing-box/adapter"
)

// Nil embedded interfaces intentionally prohibit any base lifecycle or dial.
type nfHubMasqueProvider struct {
	adapter.Outbound
	status adapter.NFMasqueSessionStatus
	calls  int
}

func (p *nfHubMasqueProvider) NFMasqueSessionStatus() adapter.NFMasqueSessionStatus {
	p.calls++
	return p.status
}

type nfHubWireGuardProvider struct {
	adapter.Endpoint
	status adapter.NFWireGuardSessionStatus
	calls  int
}

func (p *nfHubWireGuardProvider) NFWireGuardSessionStatus() adapter.NFWireGuardSessionStatus {
	p.calls++
	return p.status
}

func TestNFHubPassiveSessionDiagnostics(t *testing.T) {
	m := &nfHubMasqueProvider{status: adapter.NFMasqueSessionStatus{
		State: "retry_wait", RetryAtMillis: 1234, ConsecutiveSetupFailures: 2,
	}}
	w := &nfHubWireGuardProvider{status: adapter.NFWireGuardSessionStatus{
		Status: "partial", TransportReady: true, DeviceState: "up", PeerCount: 2, Established: 1, Unknown: 1,
	}}
	outboundLookups, endpointLookups := 0, 0
	outbounds := func(tag string) (adapter.Outbound, bool) {
		outboundLookups++
		switch tag {
		case "local-masque":
			return m, true
		case "local-wireguard":
			return w, true
		default:
			return nil, false
		}
	}
	endpoints := func(tag string) (adapter.Endpoint, bool) {
		endpointLookups++
		switch tag {
		case "local-wireguard":
			return w, true
		case "other":
			return struct{ adapter.Endpoint }{}, true
		default:
			return nil, false
		}
	}
	if got := nfHubMasqueStatus("", outbounds); got.State != "invalid_tag" {
		t.Fatalf("invalid MASQUE tag: %+v", got)
	}
	if got := nfHubWireGuardStatus("", endpoints); got.Status != "invalid_tag" {
		t.Fatalf("invalid WireGuard tag: %+v", got)
	}
	if outboundLookups != 0 || endpointLookups != 0 {
		t.Fatal("empty tags must not be resolved")
	}
	if got := nfHubMasqueStatus("missing", nil); got.State != "service_unavailable" {
		t.Fatalf("missing service: %+v", got)
	}
	if got := nfHubWireGuardStatus("missing", nil); got.Status != "service_unavailable" {
		t.Fatalf("missing service: %+v", got)
	}
	if got := nfHubMasqueStatus("missing", outbounds); got.State != "outbound_not_found" {
		t.Fatalf("missing outbound: %+v", got)
	}
	if got := nfHubWireGuardStatus("missing", endpoints); got.Status != "endpoint_not_found" {
		t.Fatalf("missing endpoint: %+v", got)
	}
	if got := nfHubMasqueStatus("local-wireguard", outbounds); got.State != "outbound_unsupported" {
		t.Fatalf("unsupported MASQUE tag: %+v", got)
	}
	if got := nfHubWireGuardStatus("other", endpoints); got.Status != "endpoint_unsupported" {
		t.Fatalf("unsupported WireGuard tag: %+v", got)
	}
	if m.calls != 0 || w.calls != 0 {
		t.Fatal("unsupported or missing tags must not sample any provider")
	}

	wantM := NFMasqueSessionStatus{State: "retry_wait", RetryAtMillis: 1234, ConsecutiveSetupFailures: 2}
	gotM := nfHubMasqueStatus("local-masque", outbounds)
	if gotM == nil || *gotM != wantM || m.calls != 1 || w.calls != 0 {
		t.Fatalf("MASQUE snapshot: %+v, calls=%d/%d", gotM, m.calls, w.calls)
	}
	wantW := NFWireGuardSessionStatus{Status: "partial", TransportReady: true, DeviceState: "up", PeerCount: 2, Established: 1, Unknown: 1}
	gotW := nfHubWireGuardStatus("local-wireguard", endpoints)
	if gotW == nil || *gotW != wantW || w.calls != 1 || m.calls != 1 {
		t.Fatalf("WireGuard snapshot: %+v, calls=%d/%d", gotW, m.calls, w.calls)
	}
	gotM.State = "caller-modified"
	gotW.Status = "caller-modified"
	if m.status.State != "retry_wait" || w.status.Status != "partial" {
		t.Fatal("returned snapshot must not mutate the provider")
	}

	m.status = adapter.NFMasqueSessionStatus{State: "cancelled"}
	w.status = adapter.NFWireGuardSessionStatus{Status: "transport_not_ready"}
	if got := nfHubMasqueStatus("local-masque", outbounds); *got != (NFMasqueSessionStatus{State: "cancelled"}) {
		t.Fatalf("retired MASQUE state: %+v", got)
	}
	if got := nfHubWireGuardStatus("local-wireguard", endpoints); *got != (NFWireGuardSessionStatus{Status: "transport_not_ready"}) {
		t.Fatalf("retired WireGuard state: %+v", got)
	}
}
