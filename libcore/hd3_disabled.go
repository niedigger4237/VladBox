//go:build !android || !nf_hd3_vpn

package libcore

func HandshakeDetourSupported() bool { return false }

func writeHDEvent(string) {}
