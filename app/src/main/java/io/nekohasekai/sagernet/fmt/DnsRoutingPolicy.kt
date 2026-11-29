package io.nekohasekai.sagernet.fmt

/** Keep the persisted dnsMain values compatible with existing installations. */
internal object DnsRoutingPolicy {
    data class Plan(val useRemote: Boolean, val finalServer: String, val proxyRuleServer: String)

    /** Platform local/DHCP transports cannot reliably honor a proxy detour.
     * In particular the embedded Android local transport calls netd directly.
     * Never silently turn a selected Remote DNS into an upstream local query.
     */
    fun requireRemoteAddress(address: String): String {
        val value = address.trim()
        val scheme = value.substringBefore("://", "").lowercase(java.util.Locale.ROOT)
        require(!value.equals("local", ignoreCase = true) && scheme !in setOf("local", "dhcp")) {
            "Remote DNS requires a network DNS server (UDP, TCP, DoH, DoT, DoQ or HTTP/3). Use System DNS or Direct DNS for local/DHCP resolution."
        }
        return value
    }

    /** Split follows the same effective default outbound as the traffic route.
     * Preserve the stored mode values; unknown outbounds default to Proxy. */
    fun defaultOutboundDirect(routeFinal: String, forTest: Boolean): Boolean =
        !forTest && routeFinal == "direct"

    fun resolve(mode: String, forTest: Boolean, defaultOutboundDirect: Boolean): Plan {
        if (forTest || mode == "direct_only") return Plan(false, "dns-direct", "dns-direct")
        val finalServer = if (mode == "direct" && defaultOutboundDirect) "dns-direct" else "dns-remote"
        return Plan(true, finalServer, "dns-remote")
    }
}
