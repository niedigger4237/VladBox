package com.niefigger.hub.config.dns

import com.niefigger.hub.fmt.TAG_PROXY
import com.niefigger.hub.fmt.buildDnsServer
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

    @Test fun explicitProxyProfilesUseSameDnsAsDefaultProxy() {
        for (mode in listOf("direct", "remote", "direct_only")) {
            for (direct in listOf(false, true)) {
                val plan = DnsRoutingPolicy.resolve(mode, false, direct)
                val expected = if (mode == "direct_only") "dns-direct" else "dns-remote"
                assertEquals(expected, plan.automaticTarget(0L, "proxy"))
                assertEquals(expected, plan.automaticTarget(42L, "pinned-profile"))
                assertEquals(expected, plan.automaticTarget(42L, "proxy"))
                assertEquals("dns-direct", plan.automaticTarget(-1L, "bypass"))
                assertEquals("block", plan.automaticTarget(-2L, "block"))
                assertEquals(null, plan.automaticTarget(42L, ""))
                assertEquals(null, plan.automaticTarget(-3L, "unknown"))
            }
        }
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

    @Test fun primaryDnsSelectionMatchesGeneratedTransportAndBootstrapHost() {
        val plan = DnsRoutingPolicy.resolve("remote", false, false)
        val selected = DnsRoutingPolicy.servers(plan,
            "# comment\nhttps://9.9.9.9/dns-query\n1.1.1.1") {
            "# comment\nhttps://dns.example:8443/custom\nhttps://unused.example/dns-query"
        }
        assertEquals("9.9.9.9", selected.direct.host)
        assertEquals("dns.example", selected.remoteHostname)
        val remote = buildDnsServer(requireNotNull(selected.remote), "dns-remote", "dns-direct").apply {
            detour = TAG_PROXY
        }.asMap()
        assertEquals("dns.example", remote["server"])
        assertEquals("dns-direct", remote["domain_resolver"])
        assertEquals("proxy", remote["detour"])
        assertEquals(8443, (remote["server_port"] as Number).toInt())
        assertEquals("/custom", remote["path"])
        val numeric = DnsRoutingPolicy.servers(plan, "local") { "tls://[2001:db8::1]:853" }
        assertEquals(null, numeric.remoteHostname)
        val ipv6 = buildDnsServer(requireNotNull(numeric.remote), "dns-remote", "dns-direct").asMap()
        assertEquals("2001:db8::1", ipv6["server"])
        assertEquals(null, ipv6["domain_resolver"])
    }

    @Test fun disabledRemoteDoesNotReadOrValidateItsSettings() {
        for (plan in listOf(DnsRoutingPolicy.resolve("direct_only", false, true),
            DnsRoutingPolicy.resolve("remote", true, false))) {
            val selected = DnsRoutingPolicy.servers(plan, "local") { error("Remote settings accessed") }
            assertEquals("local", selected.direct.type)
            assertEquals(null, selected.remote)
            assertEquals(null, selected.remoteHostname)
            assertEquals("dns-direct", plan.finalServer)
        }
    }

    @Test fun invalidPrimaryCannotSilentlyFallBackToUnusedAddress() {
        val plan = DnsRoutingPolicy.resolve("remote", false, false)
        for (address in listOf("", "# comment", "local\n1.1.1.1", "dns.example:abc\n1.1.1.1")) {
            assertTrue(address, runCatching {
                DnsRoutingPolicy.servers(plan, "1.1.1.1") { address }
            }.isFailure)
        }
        assertTrue(runCatching {
            DnsRoutingPolicy.servers(plan, "invalid:bad\n1.1.1.1") { "9.9.9.9" }
        }.isFailure)
    }

}
