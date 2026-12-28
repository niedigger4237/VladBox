package libcore

// GetNFMasqueSessionStatus reads a single explicitly tagged outbound. A busy
// lifecycle returns a status rather than waiting for Start/Close to finish.
func (b *BoxInstance) GetNFMasqueSessionStatus(tag string) *NFMasqueSessionStatus {
	if tag == "" || b == nil {
		return nfHubMasqueStatus(tag, nil)
	}
	if !b.access.TryLock() {
		return &NFMasqueSessionStatus{State: "busy"}
	}
	defer b.access.Unlock()
	if b.state != 1 || b.Box == nil || b.ctx == nil || b.ctx.Err() != nil {
		return nfHubMasqueStatus(tag, nil)
	}
	manager := b.Box.Outbound()
	if manager == nil {
		return nfHubMasqueStatus(tag, nil)
	}
	return nfHubMasqueStatus(tag, manager.Outbound)
}

// GetNFWireGuardSessionStatus reads a single explicitly tagged endpoint. No
// network refresh, selector change, or other lifecycle operation is initiated.
func (b *BoxInstance) GetNFWireGuardSessionStatus(tag string) *NFWireGuardSessionStatus {
	if tag == "" || b == nil {
		return nfHubWireGuardStatus(tag, nil)
	}
	if !b.access.TryLock() {
		return &NFWireGuardSessionStatus{Status: "busy"}
	}
	defer b.access.Unlock()
	if b.state != 1 || b.Box == nil || b.ctx == nil || b.ctx.Err() != nil {
		return nfHubWireGuardStatus(tag, nil)
	}
	manager := b.Box.Endpoint()
	if manager == nil {
		return nfHubWireGuardStatus(tag, nil)
	}
	return nfHubWireGuardStatus(tag, manager.Get)
}
