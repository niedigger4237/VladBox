package com.niefigger.hub.config.dns

import com.niefigger.hub.IPv6Mode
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

    @Test fun automaticGlobalStrategyFollowsIpv6ModeAndInheritsUnknownDefault() {
        val expected = mapOf(
            IPv6Mode.DISABLE to "ipv4_only",
            IPv6Mode.ENABLE to "prefer_ipv4",
            IPv6Mode.PREFER to "prefer_ipv6",
            IPv6Mode.ONLY to "ipv6_only",
            -1 to null,
            99 to null,
        )
        for ((mode, strategy) in expected) {
            assertEquals(strategy, DnsRuleStrategy.globalStrategy("auto", mode))
            assertEquals(strategy, DnsRuleStrategy.globalStrategy("", mode))
        }
    }

    @Test fun explicitStrategyRetainsPrecedenceAndOriginalUnvalidatedValue() {
        for (mode in listOf(IPv6Mode.DISABLE, IPv6Mode.ENABLE, IPv6Mode.PREFER, IPv6Mode.ONLY, -1)) {
            for (strategy in listOf("ipv4_only", "prefer_ipv4", "prefer_ipv6", "ipv6_only", "unknown", " auto ", " ")) {
                assertEquals(strategy, DnsRuleStrategy.globalStrategy(strategy, mode))
            }
        }
    }

    @Test fun fakeIpAdmissionUsesEffectiveDnsStrategyNotOnlyIpv6Mode() {
        val requested = DnsRuleStrategy.fakeDnsRequested(true, false, true)
        assertFalse(DnsRuleStrategy.fakeDnsEnabled(requested,
            DnsRuleStrategy.globalStrategy("ipv6_only", IPv6Mode.ENABLE)))
        assertFalse(DnsRuleStrategy.fakeDnsEnabled(requested,
            DnsRuleStrategy.globalStrategy("auto", IPv6Mode.ONLY)))
        assertTrue(DnsRuleStrategy.fakeDnsEnabled(requested,
            DnsRuleStrategy.globalStrategy("prefer_ipv4", IPv6Mode.ONLY)))
    }
}
