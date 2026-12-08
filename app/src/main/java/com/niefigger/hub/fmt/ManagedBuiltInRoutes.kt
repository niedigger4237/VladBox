package com.niefigger.hub.fmt

import com.google.gson.JsonArray
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.utils.JavaUtil.gson

/** Prepend managed route actions, append built-in tail, and capture only the DNS hijack prefix. */
internal fun appendManagedBuiltInRoutes(
    route: RouteOptions, entryInbounds: List<String>, hijack: DnsHijackPolicy.Plan,
    resolveDestination: () -> Boolean, resolveStrategy: () -> String, bypassLan: () -> Boolean,
): JsonArray? {
    var expectedDnsHijackHead: JsonArray? = null
    // built-in route rules. sing-box >= 1.13: sniff / resolve / hijack-dns
    // are rule actions instead of inbound fields.
    val headRules = mutableListOf<Rule_DefaultOptions>()
    if (hijack.sniff != DnsHijackPolicy.Sniff.NONE) {
        // Protocol-based DNS capture requires sniffing even if general
        // Traffic Sniffing is disabled. Limit that case to DNS only.
        headRules += Rule_DefaultOptions().apply {
            inbound = entryInbounds
            action = "sniff"
            if (hijack.sniff == DnsHijackPolicy.Sniff.DNS_ONLY) sniffer = listOf("dns")
        }
    }
    if (hijack.protocol) headRules += Rule_DefaultOptions().apply {
        protocol = listOf("dns")
        action = "hijack-dns"
    }
    if (hijack.port) headRules += Rule_DefaultOptions().apply {
        port = listOf(53)
        action = "hijack-dns"
    }
    if (hijack.protocol || hijack.port) {
        expectedDnsHijackHead = gson.toJsonTree(headRules.map { it.asMap() }).asJsonArray
    }
    if (resolveDestination()) {
        headRules += Rule_DefaultOptions().apply {
            inbound = entryInbounds
            action = "resolve"
            strategy = resolveStrategy()
        }
    }
    route.rules.addAll(0, headRules)

    if (bypassLan()) {
        route.rules.add(Rule_DefaultOptions().apply {
            outbound = TAG_BYPASS
            ip_is_private = true
        })
    }
    // block mcast
    route.rules.add(Rule_DefaultOptions().apply {
        ip_cidr = listOf("224.0.0.0/3", "ff00::/8")
        source_ip_cidr = listOf("224.0.0.0/3", "ff00::/8")
        action = "reject"
    })
    return expectedDnsHijackHead
}
