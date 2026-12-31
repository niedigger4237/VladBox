//go:build android && nf_hd3_vpn

package libcore

// Android retains the physical network handle. Only the current VPN
// session epoch crosses the bridge. Zero means no verified underlay.
func (w *boxPlatformInterfaceWrapper) HandshakeNetworkGeneration() int64 {
	if !isBgProcess || intfBox == nil {
		return 0
	}
	return intfBox.HandshakeNetworkGeneration()
}
