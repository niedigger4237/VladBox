//go:build android && nf_hd3_vpn

package libcore

import (
	"errors"

	"github.com/sagernet/sing-box/option"
)

// HandshakeDetourSupported reports a build capability, not session readiness.
func HandshakeDetourSupported() bool {
	// Require the NF extension at compile time. Keep go mod tidy usable
	// against the ordinary pin, which has no HD3-only import paths.
	_ = option.WireGuardEndpointOptions{}.NFHandshakeDetour
	return true
}

func (w *boxPlatformInterfaceWrapper) BindHandshakeDetourSocket(fd int, expected int64) (int64, error) {
	if !isBgProcess || intfBox == nil {
		return 0, errors.New("HD3 requires a live VPN service")
	}
	return intfBox.BindHandshakeDetourSocket(int32(fd), expected)
}
