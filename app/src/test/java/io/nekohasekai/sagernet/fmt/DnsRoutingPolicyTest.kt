package io.nekohasekai.sagernet.fmt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsRoutingPolicyTest {
    @Test fun splitPreservesExistingDirectDefault() {
        assertEquals(DnsRoutingPolicy.Plan(true, "dns-direct", "dns-remote"),
            DnsRoutingPolicy.resolve("direct", false))
    }
    @Test fun remotePreferredPreservesExistingRemoteDefault() {
        assertEquals(DnsRoutingPolicy.Plan(true, "dns-remote", "dns-remote"),
            DnsRoutingPolicy.resolve("remote", false))
    }
    @Test fun directOnlyNeverReferencesManagedRemote() {
        assertEquals(DnsRoutingPolicy.Plan(false, "dns-direct", "dns-direct"),
            DnsRoutingPolicy.resolve("direct_only", false))
    }
    @Test fun urlTestAlwaysDirect() {
        for (mode in listOf("direct", "remote", "direct_only"))
            assertEquals(DnsRoutingPolicy.Plan(false, "dns-direct", "dns-direct"),
                DnsRoutingPolicy.resolve(mode, true))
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
