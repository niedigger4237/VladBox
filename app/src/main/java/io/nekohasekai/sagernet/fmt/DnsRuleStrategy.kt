package io.nekohasekai.sagernet.fmt

/** FakeIP policy for the managed Modern DNS engine. No Legacy overrides. */
internal object DnsRuleStrategy {
    fun fakeDnsRequested(enabled: Boolean, forTest: Boolean, vpn: Boolean): Boolean =
        enabled && !forTest && vpn

    fun fakeDnsEnabled(requested: Boolean, strategy: String?): Boolean =
        requested && strategy != "ipv6_only"

    val fakeQueryTypes: List<String> = listOf("A", "AAAA")
}
