package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.BootstrapDnsPolicy
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import com.niefigger.hub.SingBoxOptions.DNSOptions
import org.junit.Assert.*
import org.junit.Test

class DnsServerAddressTest {
    @Test fun typedTransportsAndAliases() {
        for ((input, type) in mapOf("1.1.1.1" to "udp", "tcp://9.9.9.9:53" to "tcp",
            "dot://dns.google:853" to "tls", "doh://dns.google/dns-query" to "https",
            "doq://dns.example" to "quic", "http3://dns.example/custom" to "h3",
            "udp://[2001:db8::1]:53" to "udp", "2001:db8::1" to "udp")) {
            assertEquals(input, type, DnsServerAddress.parse(input).type)
        }
        val doh = buildDnsServer("https://dns.example:8443/custom", "dns-remote", "dns-direct").asMap()
        assertEquals("https", doh["type"])
        assertEquals("dns.example", doh["server"])
        assertEquals(8443, (doh["server_port"] as Number).toInt())
        assertEquals("/custom", doh["path"])
        assertEquals("dns-direct", doh["domain_resolver"])
        assertFalse(doh.containsKey("address"))
        val ipv6 = buildDnsServer("tls://[2001:db8::1]:853", "dns-direct", "dns-local").asMap()
        assertEquals("2001:db8::1", ipv6["server"])
        assertFalse(ipv6.containsKey("domain_resolver"))
    }

    @Test fun localAndDhcpRemainIndependent() {
        assertEquals("local", DnsServerAddress.parse("local").type)
        assertNull(DnsServerAddress.parse("dhcp://auto").interfaceName)
        assertEquals("wlan0", DnsServerAddress.parse("dhcp://wlan0").interfaceName)
        for (address in listOf("local", "dhcp://auto")) {
            val options = buildDnsServer(address, "dns-direct", "dns-local").asMap()
            assertFalse(options.containsKey("server"))
            assertFalse(options.containsKey("domain_resolver"))
        }
    }

    @Test fun invalidAuthorityCannotSilentlyChangeEndpoint() {
        for (bad in listOf("", "https://", "https:///dns-query", "1.1.1.1,2.2.2.2", "udp://1.1.1.1:abc", "tls://dns.example:",
            "dns.example:65536", "dns.example:0", "dns.example:-1", "[::1",
            "[::1]garbage", "[::1]:bad", "[1.1.1.1]", "2001:::1", "999.1.1.1",
            "udp://1.1.1.1/custom", "https://user@dns.example", "https://dns.example/#x",
            "dhcp://wlan0/extra", "ftp://dns.example", "https://dns.example?x=1")) {
            assertTrue(bad, runCatching { DnsServerAddress.parse(bad) }.isFailure)
        }
    }

    private fun assembled(plan: DnsRoutingPolicy.Plan, direct: String,
                          bootstrap: BootstrapDnsPolicy.Server? = null,
                          remote: () -> String): List<Map<String, Any>> {
        val dns = DNSOptions().apply { servers = mutableListOf() }
        appendManagedDnsServers(dns, DnsRoutingPolicy.servers(plan, direct, remote), bootstrap)
        return dns.servers.map { it.asMap() }
    }

    @Test fun managedServersKeepBootstrapDependencyOrderAndRemoteDetour() {
        val plan = DnsRoutingPolicy.resolve("remote", false, false)
        val bootstrap = BootstrapDnsPolicy.select("quad9_doh", "", "")
        val nodes = assembled(plan, "https://direct.example/dns-query", bootstrap) {
            "https://remote.example:8443/custom"
        }
        assertEquals(listOf("dns-local", "dns-bootstrap", "dns-direct", "dns-remote"),
            nodes.map { it["tag"] })
        assertEquals("local", nodes[0]["type"])
        assertEquals("9.9.9.9", nodes[1]["server"])
        assertEquals(mapOf("enabled" to true, "server_name" to "dns.quad9.net"), nodes[1]["tls"])
        assertEquals("dns-bootstrap", nodes[2]["domain_resolver"])
        assertEquals("dns-direct", nodes[3]["domain_resolver"])
        assertEquals("proxy", nodes[3]["detour"])
        assertEquals("/custom", nodes[3]["path"])
        assertTrue(nodes.take(3).none { it.containsKey("detour") })
        assertTrue(nodes.take(2).none { it.containsKey("domain_resolver") })
    }

    @Test fun systemBootstrapAndLiteralEndpointsKeepIndependentResolvers() {
        val plan = DnsRoutingPolicy.resolve("remote", false, false)
        val named = assembled(plan, "tls://direct.example") { "tls://[2001:db8::1]:853" }
        assertEquals(listOf("dns-local", "dns-direct", "dns-remote"), named.map { it["tag"] })
        assertEquals("dns-local", named[1]["domain_resolver"])
        assertFalse(named[2].containsKey("domain_resolver"))
        assertEquals("proxy", named[2]["detour"])
        for (direct in listOf("local", "dhcp://auto", "1.1.1.1")) {
            val nodes = assembled(plan, direct) { "https://remote.example/dns-query" }
            assertFalse(nodes[1].containsKey("domain_resolver"))
            assertEquals("dns-direct", nodes[2]["domain_resolver"])
        }
    }

    @Test fun directOnlyAndUrlTestNeverEmitOrReadRemoteServer() {
        for (plan in listOf(DnsRoutingPolicy.resolve("direct_only", false, false),
            DnsRoutingPolicy.resolve("remote", true, false))) {
            val nodes = assembled(plan, "local") { error("Remote settings accessed") }
            assertEquals(listOf("dns-local", "dns-direct"), nodes.map { it["tag"] })
            assertTrue(nodes.none { it.containsKey("domain_resolver") || it.containsKey("detour") })
        }
    }
}
