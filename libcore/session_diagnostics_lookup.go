package libcore

import "github.com/sagernet/sing-box/adapter"

// NFMasqueSessionStatus contains only passive local diagnostic data.
type NFMasqueSessionStatus struct {
	State                    string
	HTTPMajor                int32
	PublishedAtMillis        int64
	RetryAtMillis            int64
	ConsecutiveSetupFailures int32
}

// NFWireGuardSessionStatus contains only aggregate local diagnostic data.
// TransportReady is local initialization, not authenticated peer readiness.
type NFWireGuardSessionStatus struct {
	Status         string
	TransportReady bool
	DeviceState    string
	PeerCount      int64
	None           int64
	Handshaking    int64
	Established    int64
	Expired        int64
	Unknown        int64
}

// Both lookup helpers sample only the requested protocol provider. They do not
// resolve groups, default outbounds, start connections, or initiate recovery.
func nfHubMasqueStatus(tag string, lookup func(string) (adapter.Outbound, bool)) *NFMasqueSessionStatus {
	if tag == "" {
		return &NFMasqueSessionStatus{State: "invalid_tag"}
	}
	if lookup == nil {
		return &NFMasqueSessionStatus{State: "service_unavailable"}
	}
	outbound, found := lookup(tag)
	if !found || outbound == nil {
		return &NFMasqueSessionStatus{State: "outbound_not_found"}
	}
	provider, supported := outbound.(adapter.NFMasqueSessionStatusProvider)
	if !supported {
		return &NFMasqueSessionStatus{State: "outbound_unsupported"}
	}
	snapshot := provider.NFMasqueSessionStatus()
	return &NFMasqueSessionStatus{
		State:                    snapshot.State,
		HTTPMajor:                snapshot.HTTPMajor,
		PublishedAtMillis:        snapshot.PublishedAtMillis,
		RetryAtMillis:            snapshot.RetryAtMillis,
		ConsecutiveSetupFailures: snapshot.ConsecutiveSetupFailures,
	}
}

func nfHubWireGuardStatus(tag string, lookup func(string) (adapter.Endpoint, bool)) *NFWireGuardSessionStatus {
	if tag == "" {
		return &NFWireGuardSessionStatus{Status: "invalid_tag"}
	}
	if lookup == nil {
		return &NFWireGuardSessionStatus{Status: "service_unavailable"}
	}
	endpoint, found := lookup(tag)
	if !found || endpoint == nil {
		return &NFWireGuardSessionStatus{Status: "endpoint_not_found"}
	}
	provider, supported := endpoint.(adapter.NFWireGuardSessionStatusProvider)
	if !supported {
		return &NFWireGuardSessionStatus{Status: "endpoint_unsupported"}
	}
	snapshot := provider.NFWireGuardSessionStatus()
	return &NFWireGuardSessionStatus{
		Status:         snapshot.Status,
		TransportReady: snapshot.TransportReady,
		DeviceState:    snapshot.DeviceState,
		PeerCount:      snapshot.PeerCount,
		None:           snapshot.None,
		Handshaking:    snapshot.Handshaking,
		Established:    snapshot.Established,
		Expired:        snapshot.Expired,
		Unknown:        snapshot.Unknown,
	}
}
