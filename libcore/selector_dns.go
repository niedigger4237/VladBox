package libcore

// selectOutboundAndInvalidateDNS leaves the cache alone on rejected selections.
func selectOutboundAndInvalidateDNS(tag string, selectOutbound func(string) bool, invalidateDNS func()) bool {
	if !selectOutbound(tag) {
		return false
	}
	invalidateDNS()
	return true
}
