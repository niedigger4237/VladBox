package com.niefigger.hub.config.dns

import com.niefigger.hub.fmt.DnsServerAddress
/** Keep the persisted dnsMain values compatible with existing installations. */
internal object DnsRoutingPolicy {
    data class Plan(val useRemote: Boolean, val finalServer: String, val proxyRuleServer: String) {
        // Positive IDs pin an explicit proxy profile. They share the managed
        // Remote DNS transport, not a separate per-profile DNS detour.
        fun automaticTarget(outboundId: Long, resolvedOutboundTag: String): String? {
            if (resolvedOutboundTag.isBlank()) return null
            return when {
                outboundId == -1L -> "dns-direct"
                outboundId == -2L -> "block"
                outboundId >= 0L -> proxyRuleServer
                else -> null
            }
        }
    }

    /** The settings support commented multi-line input for compatibility.
     * Only the first active address is used by the managed single-server design.
     * Parse exactly that address, never emit bypass rules for unused entries. */
    data class Servers(val direct: DnsServerAddress.Parsed, val remote: DnsServerAddress.Parsed?) {
        val remoteHostname: String? get() = remote?.takeUnless { it.literal }?.host
    }

    private fun primaryAddress(input: String, label: String): String =
        input.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") }
            ?: throw IllegalArgumentException("No $label DNS, check your settings!")

    fun servers(plan: Plan, direct: String, remote: () -> String): Servers {
        val selectedDirect = DnsServerAddress.parse(primaryAddress(direct, "direct"))
        val selectedRemote = if (plan.useRemote) {
            DnsServerAddress.parse(requireRemoteAddress(primaryAddress(remote(), "remote")))
        } else null
        return Servers(selectedDirect, selectedRemote)
    }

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
