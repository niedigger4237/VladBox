package io.nekohasekai.sagernet.fmt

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
}
