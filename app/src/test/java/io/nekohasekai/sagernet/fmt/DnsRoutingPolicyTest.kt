package io.nekohasekai.sagernet.fmt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsRoutingPolicyTest {
    @Test fun splitFollowsDefaultOutbound() {
        assertEquals(DnsRoutingPolicy.Plan(true, "dns-remote", "dns-remote"),
            DnsRoutingPolicy.resolve("direct", false, false))
        assertEquals(DnsRoutingPolicy.Plan(true, "dns-direct", "dns-remote"),
            DnsRoutingPolicy.resolve("direct", false, true))
    }
    @Test fun remotePreferredPreservesExistingRemoteDefault() {
        for (direct in listOf(false, true))
            assertEquals(DnsRoutingPolicy.Plan(true, "dns-remote", "dns-remote"),
                DnsRoutingPolicy.resolve("remote", false, direct))
    }
    @Test fun directOnlyNeverReferencesManagedRemote() {
        for (direct in listOf(false, true))
            assertEquals(DnsRoutingPolicy.Plan(false, "dns-direct", "dns-direct"),
                DnsRoutingPolicy.resolve("direct_only", false, direct))
    }
    @Test fun urlTestAlwaysDirect() {
        for (mode in listOf("direct", "remote", "direct_only"))
            for (direct in listOf(false, true))
                assertEquals(DnsRoutingPolicy.Plan(false, "dns-direct", "dns-direct"),
                    DnsRoutingPolicy.resolve(mode, true, direct))
    }
    @Test fun effectiveDefaultOutboundMatchesTrafficRouting() {
        assertEquals(true, DnsRoutingPolicy.defaultOutboundDirect("direct", false))
        assertEquals(false, DnsRoutingPolicy.defaultOutboundDirect("proxy", false))
        assertEquals(false, DnsRoutingPolicy.defaultOutboundDirect("unknown", false))
        assertEquals(false, DnsRoutingPolicy.defaultOutboundDirect("direct", true))
    }

    @Test fun remoteDnsCannotSilentlyUsePlatformLocalOrDhcp() {
        for (address in listOf("local", " LOCAL ", "dhcp://auto", "DHCP://wlan0", "local://system")) {
            assertTrue(address, runCatching { DnsRoutingPolicy.requireRemoteAddress(address) }.isFailure)
        }
        for (address in listOf("1.1.1.1", "udp://1.1.1.1", "tcp://9.9.9.9", "https://dns.google/dns-query",
            "tls://dns.quad9.net", "quic://dns.example", "h3://dns.example")) {
            assertEquals(address, DnsRoutingPolicy.requireRemoteAddress(address))
        }
    }
}
