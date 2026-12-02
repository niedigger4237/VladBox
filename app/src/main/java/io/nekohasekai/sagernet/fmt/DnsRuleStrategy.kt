package io.nekohasekai.sagernet.fmt

/** A matching default strategy makes a DNS route-rule override redundant.
 * Keep real overrides until a behavior-preserving migration is available.
 * Do not apply this to outbound domain_resolver or route resolve actions.
 */
internal object DnsRuleStrategy {
    fun overrideOrNull(rule: String?, default: String?): String? =
        rule?.takeIf { it.isNotBlank() && it != default }

    fun isModern(mode: String): Boolean = mode == "modern"

    fun requireModern(mode: String): Boolean {
        require(mode == "modern" || mode == "legacy") { "Invalid DNS engine mode. Select Modern or Legacy DNS." }
        return isModern(mode)
    }

    fun globalStrategy(modern: Boolean, legacyDefault: String?, modernPreference: String?): String? =
        if (modern) modernPreference else legacyDefault

    fun ruleOverride(modern: Boolean, rule: String?, default: String?): String? =
        if (modern) null else overrideOrNull(rule, default)

    /** Legacy per-resolver strategies apply to explicit targets as well as
     * automatic routing. Local/bootstrap have no separate strategy setting. */
    fun targetOverride(modern: Boolean, target: String, direct: String?, remote: String?, default: String?): String? =
        ruleOverride(modern, when (target) {
            "dns-direct" -> direct
            "dns-remote" -> remote
            else -> null
        }, default)

    fun fakeDnsRequested(enabled: Boolean, forTest: Boolean, vpn: Boolean): Boolean =
        enabled && !forTest && vpn

    fun fakeDnsEnabled(requested: Boolean, modern: Boolean, default: String?): Boolean =
        requested && !(modern && default == "ipv6_only")

    fun fakeQueryTypes(modern: Boolean): List<String>? =
        if (modern) listOf("A", "AAAA") else null

    data class FakeDnsPolicy(val ruleOverride: String?, val ipv6Range: String?)

    /**
     * The pinned sing-box FakeIP transport returns NOERROR with no answers
     * when the requested address family has no configured range. Removing
     * the IPv6 range therefore replaces the IPv4-only rule for A/AAAA
     * exchanges without changing rule order or redirecting AAAA elsewhere.
     * IPv6-only global strategy needs an explicit exception; the DNS client
     * would reject an A query before calling the FakeIP transport.
     *
     * Unknown default values are deliberately not modernized.
     */
    fun fakeDnsPolicy(default: String?): FakeDnsPolicy =
        when (default) {
            null, "", "prefer_ipv4", "prefer_ipv6", "ipv4_only" ->
                FakeDnsPolicy(null, null)
            else -> FakeDnsPolicy(overrideOrNull("ipv4_only", default), "fc00::/18")
        }
}
