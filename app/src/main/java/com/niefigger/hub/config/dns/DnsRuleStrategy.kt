package com.niefigger.hub.config.dns

import com.niefigger.hub.IPv6Mode

/** Global DNS strategy and FakeIP policy for the managed Modern DNS engine. No Legacy overrides. */
internal object DnsRuleStrategy {
    /** Explicit settings take precedence; unknown automatic modes inherit core defaults. */
    fun globalStrategy(configured: String, ipv6Mode: Int): String? {
        val s = configured.takeUnless { it == "auto" }.orEmpty()
        if (s.isNotEmpty()) {
            return s
        }
        return when (ipv6Mode) {
            IPv6Mode.DISABLE -> "ipv4_only"
            IPv6Mode.ENABLE -> "prefer_ipv4"
            IPv6Mode.PREFER -> "prefer_ipv6"
            IPv6Mode.ONLY -> "ipv6_only"
            else -> null
        }
    }

    fun fakeDnsRequested(enabled: Boolean, forTest: Boolean, vpn: Boolean): Boolean =
        enabled && !forTest && vpn

    fun fakeDnsEnabled(requested: Boolean, strategy: String?): Boolean =
        requested && strategy != "ipv6_only"

    val fakeQueryTypes: List<String> = listOf("A", "AAAA")
}
