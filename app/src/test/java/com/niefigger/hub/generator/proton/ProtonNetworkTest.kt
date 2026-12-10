package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.proton.ProtonNetwork
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.bouncycastle.util.encoders.Base64
import java.net.InetAddress
import java.math.BigInteger
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf

class ProtonNetworkTest {
    private val key = Base64.toBase64String(ByteArray(32) { 7 })
    private val options = Conf.Options(defaultI1 = "<b 0x01020304>")
    private fun source(address: String = "10.2.0.2/32", dns: String = "10.2.0.1",
                       allowed: String = "0.0.0.0/0", endpoint: String = "192.0.2.1:51820") =
        ProtonParser.parse(ProtonParser.Source("sample.conf", """
            [Interface]
            PrivateKey = $key
            Address = $address
            DNS = $dns
            [Peer]
            PublicKey = $key
            AllowedIPs = $allowed
            Endpoint = $endpoint
        """.trimIndent()))

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid configuration")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    private fun contains(routes: List<String>, host: String): Boolean {
        val ip = InetAddress.getByName(host).address
        val value = BigInteger(1, ip)
        return routes.any { route ->
            val network = InetAddress.getByName(route.substringBefore('/')).address
            val length = route.substringAfter('/').toInt()
            network.size == ip.size &&
                BigInteger(1, network).shiftRight(ip.size * 8 - length) ==
                value.shiftRight(ip.size * 8 - length)
        }
    }

    @Test fun validatesNumericAddressesAndAddsMissingHostPrefixes() {
        val p = source("10.2.0.2, 2001:db8::2", "10.2.0.1, 2001:db8::53",
            "192.0.2.1, 2001:db8::1", "[2001:db8::10]:443")
        assertEquals(listOf("10.2.0.2/32", "2001:db8::2/128"), p.addresses)
        assertEquals(listOf("192.0.2.1/32", "2001:db8::1/128"), p.allowedIps)
        assertEquals(listOf("10.2.0.1", "2001:db8::53"), p.dns)
        assertEquals("[2001:db8::10]:443", Conf.endpoint(p, options))
        assertEquals("10.2.0.2/24", ProtonNetwork.address("10.2.0.2/24"))
    }

    @Test fun rejectsMalformedIpFieldsAndPrefixes() {
        for (bad in listOf("example.com", "10.2.0.256", "010.2.0.2", "10.2.0.2/33",
            "2001:db8:::2", "2001:db8::2/129", "fe80::1%eth0", "10.2.0.2/-1",
            "::ffff:192.0.2.1", "10.2.0.2/24/32")) {
            rejects { source(address = bad) }
            rejects { source(allowed = bad) }
        }
        for (bad in listOf("example.com", "10.2.0.1/32", "300.1.1.1", "2001::db8::1")) {
            rejects { source(dns = bad) }
        }
    }

    @Test fun excludesLanWithoutAddingIpv6AndKeepsPrivateDns() {
        val routes = ProtonNetwork.excludeLan(listOf("0.0.0.0/0"), listOf("10.2.0.1"))
        assertTrue(routes.all { ':' !in it })
        assertTrue(contains(routes, "8.8.8.8"))
        assertTrue(contains(routes, "10.2.0.1"))
        assertFalse(contains(routes, "10.2.0.2"))
        for (host in listOf("192.168.1.1", "172.16.0.1", "127.0.0.1", "169.254.1.1")) {
            assertFalse(contains(routes, host))
        }
    }

    @Test fun splitRoutesNeverExpandAndDnsOutsideOriginalStaysOutside() {
        val routes = ProtonNetwork.excludeLan(listOf("192.0.2.0/24", "10.0.0.0/8"), listOf("10.2.0.1", "1.1.1.1"))
        assertEquals(setOf("192.0.2.0/24", "10.2.0.1/32"), routes.toSet())
        assertFalse(contains(routes, "192.0.3.1"))
        assertFalse(contains(routes, "1.1.1.1"))
        assertTrue(ProtonNetwork.excludeLan(listOf("192.168.0.0/16"), emptyList()).isEmpty())
    }

    @Test fun ipv6ExclusionPreservesPublicAddressesAndPrivateDns() {
        val routes = ProtonNetwork.excludeLan(listOf("::/0"), listOf("fd00::53"))
        assertTrue(routes.all { ':' in it })
        assertTrue(contains(routes, "2001:db8::1"))
        assertTrue(contains(routes, "fd00::53"))
        assertFalse(contains(routes, "fd00::54"))
        assertFalse(contains(routes, "fc00::1"))
        assertFalse(contains(routes, "fe80::1"))
        assertFalse(contains(routes, "::1"))
    }

    @Test fun confFormatsApplyExclusionButStructuredFormatsPreserveRoutes() {
        val p = source()
        val selected = options.copy(excludeLan = true)
        for (format in listOf(Conf.Format.AWG, Conf.Format.WIRESOCK)) {
            val output = Conf.export(p, selected.copy(format = format)).text
            val routes = output.lineSequence().first { it.startsWith("AllowedIPs = ") }
                .substringAfter(" = ").split(", ")
            assertTrue(contains(routes, "10.2.0.1"))
            assertFalse(contains(routes, "192.168.0.1"))
            assertTrue(routes.all { ':' !in it })
        }
        val yaml = ProtonStructuredExporter.clash(listOf(p), selected.copy(format = Conf.Format.CLASH)).text
        assertTrue(yaml.contains("allowed-ips: [\"0.0.0.0/0\"]"))
        assertTrue(yaml.contains("ip: \"10.2.0.2\""))
        val json = JSONObject(ProtonStructuredExporter.xray(p, selected.copy(format = Conf.Format.XRAY), 0).text)
        val wg = json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings")
        assertEquals("10.2.0.1", wg.getJSONArray("remoteDNS").getString(0))
        assertEquals("0.0.0.0/0", wg.getJSONArray("peers").getJSONObject(0).getJSONArray("allowedIPs").getString(0))
    }

    @Test fun rejectsLossyClashAddressConversionAndTooSmallIpv6Mtu() {
        rejects { ProtonStructuredExporter.clash(listOf(source(address = "10.2.0.2/32, 10.2.0.3/32")),
            options.copy(format = Conf.Format.CLASH)) }
        val p = source(address = "10.2.0.2/32, 2001:db8::2/128")
        rejects { Conf.export(p, options.copy(mtu = 1279)) }
        val yaml = ProtonStructuredExporter.clash(listOf(p), options.copy(format = Conf.Format.CLASH, mtu = 1280)).text
        assertTrue(yaml.contains("ipv6: \"2001:db8::2\""))
    }
}
