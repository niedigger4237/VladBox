package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class DnsRuleStrategyTest {
    @Test fun fakeDnsOnlyHandlesAddressQueriesAndRespectsIpv6Only() {
        assertEquals(listOf("A", "AAAA"), DnsRuleStrategy.fakeQueryTypes)
        assertFalse(DnsRuleStrategy.fakeDnsEnabled(true, "ipv6_only"))
        for (strategy in listOf(null, "", "prefer_ipv4", "prefer_ipv6", "ipv4_only")) {
            assertTrue(DnsRuleStrategy.fakeDnsEnabled(true, strategy))
            assertFalse(DnsRuleStrategy.fakeDnsEnabled(false, strategy))
        }
    }

    @Test fun fakeDnsRequiresManagedVpnInbound() {
        assertTrue(DnsRuleStrategy.fakeDnsRequested(true, false, true))
        assertFalse(DnsRuleStrategy.fakeDnsRequested(true, true, true))
        assertFalse(DnsRuleStrategy.fakeDnsRequested(false, false, true))
        repeat(4) { assertFalse(DnsRuleStrategy.fakeDnsRequested(true, false, false)) }
    }
}
