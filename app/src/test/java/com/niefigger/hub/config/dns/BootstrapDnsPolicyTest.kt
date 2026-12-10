package com.niefigger.hub.config.dns

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapDnsPolicyTest {
    @Test fun systemPreservesExistingBootstrap() {
        assertNull(BootstrapDnsPolicy.select("system", "invalid", "invalid"))
    }

    @Test fun allProviderTransports() {
        for ((provider, ip, name) in listOf(
            Triple("cloudflare", "1.1.1.1", "cloudflare-dns.com"),
            Triple("quad9", "9.9.9.9", "dns.quad9.net"),
            Triple("google", "8.8.8.8", "dns.google")
        )) {
            assertEquals(BootstrapDnsPolicy.Server("udp", ip), BootstrapDnsPolicy.select(provider, "", ""))
            assertEquals(BootstrapDnsPolicy.Server("https", ip, tlsName = name), BootstrapDnsPolicy.select(provider + "_doh", "", ""))
            assertEquals(BootstrapDnsPolicy.Server("tls", ip, tlsName = name), BootstrapDnsPolicy.select(provider + "_dot", "", ""))
        }
    }

    @Test fun customLiteralsAndTls() {
        assertEquals(BootstrapDnsPolicy.Server("udp", "1.1.1.1"), BootstrapDnsPolicy.parse("1.1.1.1", ""))
        assertEquals(BootstrapDnsPolicy.Server("tcp", "9.9.9.9", 5353), BootstrapDnsPolicy.parse("tcp://9.9.9.9:5353", ""))
        assertEquals(BootstrapDnsPolicy.Server("https", "2606:4700:4700::1111", 8443, "/custom", "cloudflare-dns.com"),
            BootstrapDnsPolicy.parse("https://[2606:4700:4700::1111]:8443/custom", "cloudflare-dns.com"))
        assertEquals(BootstrapDnsPolicy.Server("tls", "2001:4860:4860::8888"), BootstrapDnsPolicy.parse("tls://2001:4860:4860::8888", ""))
    }

    @Test fun rejectsRecursiveOrMalformedEndpoints() {
        for (address in listOf("dns.google", "https://dns.google/dns-query", "local", "dhcp://auto",
            "1.2.3.999", "1.2.3.4:0", "1.2.3.4:65536", "1.2.3.4:", "udp://1.2.3.4/path",
            "https://user@1.1.1.1/dns-query", "https://1.1.1.1/#x", "https://[bad::host]", "https://1.1.1.1?x"))
            assertTrue(address, runCatching { BootstrapDnsPolicy.parse(address, "") }.isFailure)
        assertTrue(runCatching { BootstrapDnsPolicy.parse("tls://1.1.1.1", "bad/name") }.isFailure)
    }

    @Test fun sharedParserRejectsEmptyHostsAndLists() {
        for (address in listOf("https:///dns-query", "1.1.1.1,9.9.9.9",
            "https://[::1]garbage", "https://1.1.1.1/\u0000", "quic://1.1.1.1")) {
            assertTrue(address, runCatching { BootstrapDnsPolicy.parse(address, "") }.isFailure)
        }
    }

    @Test fun encryptedPresetUsesLiteralEndpointAndVerifiedTls() {
        val options = BootstrapDnsPolicy.options(requireNotNull(
            BootstrapDnsPolicy.select("quad9_doh", "", ""))).asMap()
        assertEquals("dns-bootstrap", options["tag"])
        assertEquals("https", options["type"])
        assertEquals("9.9.9.9", options["server"])
        assertEquals(mapOf("enabled" to true, "server_name" to "dns.quad9.net"), options["tls"])
        assertNull(options["detour"])
        assertNull(options["domain_resolver"])
        val withoutName = BootstrapDnsPolicy.options(BootstrapDnsPolicy.parse("tls://1.1.1.1", "")).asMap()
        assertNull(withoutName["tls"])
    }


    private fun ingress(address: String) = WireGuardBean().apply {
        initializeDefaultValues()
        serverAddress = address
    }

    private fun custom(address: String, json: String) = ConfigBean().apply {
        initializeDefaultValues()
        type = 1
        serverAddress = address
        config = json
    }

    @Test fun previousHopStrategyGateAndLiteralAddressesRemainUnchanged() {
        val domains = mutableListOf<String>()
        for (address in listOf("1.1.1.1", "2001:db8::1", "[2001:db8::1]")) {
            BootstrapDnsPolicy.appendPreviousHopDomain(domains, ingress(address), "prefer_ipv4")
        }
        BootstrapDnsPolicy.appendPreviousHopDomain(domains, ingress("disabled.example"), "")
        BootstrapDnsPolicy.appendPreviousHopDomain(domains, null, "prefer_ipv4")
        BootstrapDnsPolicy.appendPreviousHopDomain(domains, ingress("hop.example"), "prefer_ipv4")
        BootstrapDnsPolicy.appendPreviousHopDomain(domains, ingress("hop.example"), "prefer_ipv4")
        assertEquals(listOf("full:hop.example", "full:hop.example"), domains)
    }

    @Test fun customIngressServerOverridesBeanAndOnlyActiveRemoteIsAdded() {
        val plan = DnsRoutingPolicy.resolve("remote", false, false)
        val servers = DnsRoutingPolicy.servers(plan, "1.1.1.1") {
            "# comment\nhttps://remote.example/dns-query\nhttps://unused.example/dns-query"
        }
        val beans = linkedSetOf<AbstractBean>(
            ingress("entry.example"),
            custom("ignored.example", """{"server":"custom.example"}"""),
            custom("fallback.example", """{"type":"socks"}"""),
            custom("ignored-ip.example", """{"server":"9.9.9.9"}"""),
            ingress("2001:db8::1")
        )
        val domains = mutableListOf("full:previous.example")
        BootstrapDnsPolicy.appendIngressDomains(domains, beans, servers)
        assertEquals(listOf("full:previous.example", "full:entry.example",
            "full:custom.example", "full:fallback.example", "full:remote.example"), domains)
    }

    @Test fun disabledOrNumericRemoteDoesNotAddBootstrapDomain() {
        for (servers in listOf(
            DnsRoutingPolicy.servers(DnsRoutingPolicy.resolve("direct_only", false, false), "local") {
                error("Remote settings accessed")
            },
            DnsRoutingPolicy.servers(DnsRoutingPolicy.resolve("remote", false, false), "local") {
                "tls://[2001:db8::1]:853"
            })) {
            val domains = mutableListOf<String>()
            BootstrapDnsPolicy.appendIngressDomains(domains, emptySet(), servers)
            assertTrue(domains.isEmpty())
        }
    }
}
