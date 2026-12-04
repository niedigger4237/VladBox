package io.nekohasekai.sagernet.fmt.wireguard

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

/** Synthetic INI fixtures. Compare parsed profile fields and the production
 * endpoint builder; real handshakes are covered separately on Android. */
class DecemberWireGuardConfRoundTripTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val peerKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })

    private fun conf(extra: String = "", peerExtra: String = "") = """
        # Name: "December fixture"
        [Interface]
        PrivateKey = $key
        Address = 10.0.0.2/32, fd00::2/128
        MTU = 1280
        ListenPort = 51821
        $extra
        [Peer]
        PublicKey = $peerKey
        Endpoint = [2001:db8::1]:51820
        AllowedIPs = 0.0.0.0/0, ::/0
        PersistentKeepalive = 0
        $peerExtra
    """.trimIndent()

    @Test fun plainWireGuardReservedAndZeroKeepaliveSurviveExport() {
        val result = WireGuardConf.parseWithWarnings(conf("DNS = 192.0.2.53", "Reserved = 1, 2, 255"))
        assertEquals(1, result.warnings.size)
        val source = result.bean
        assertFalse(source.isAmnezia)
        val text = WireGuardConf.export(source)
        assertFalse(text.contains("DNS ="))
        val restored = WireGuardConf.parse(text)
        assertEquals("December fixture", restored.name)
        assertEquals("2001:db8::1", restored.serverAddress)
        assertEquals(51820, restored.serverPort)
        assertEquals(51821, restored.wgListenPort)
        assertEquals(0, restored.persistentKeepalive)
        assertEquals(listOf(1, 2, 255), reservedBytes(restored.reserved))
        val endpoint = buildSingBoxEndpointWireguardBean(restored)
        assertEquals("wireguard", endpoint.type)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), endpoint.address)
        assertEquals(listOf(1, 2, 255), endpoint.peers.single().reserved)
    }

    @Test fun extendedAwgOptionsSurviveIniAndReachEndpoint() {
        val source = WireGuardConf.parse(conf("""
            Jc = 4
            Jmin = 40
            Jmax = 70
            S1 = 12
            S2 = 13
            S3 = 14
            S4 = 32
            H1 = 100-110
            H2 = 200-210
            H3 = 300-310
            H4 = 400-410
            I1 = <b 0x01>
            I2 = <b 0x02>
            I3 = <b 0x03>
            I4 = <b 0x04>
            I5 = <b 0x05>
            HeaderProtectionKey = $key
            ContentPaddingAddition = 1-2
            RekeyAfterTime = 120
            RekeyTimeout = 5
            RejectAfterTime = 180
            KeepaliveTimeout = 10
            MaxHandshakeAttempts = 18
            RandomTrailers = true
            DisableCookies = true
        """.trimIndent()))
        val restored = WireGuardConf.parse(WireGuardConf.export(source))
        assertTrue(restored.isAmnezia)
        assertTrue(restored.is31)
        for (field in WireGuardBean::class.java.fields.filter { it.name.startsWith("awg") }) {
            assertEquals(field.name, field.get(source), field.get(restored))
        }
        val endpoint = buildSingBoxEndpointWireguardBean(restored, fastHandshakeRetry = true)
        val awg = requireNotNull(endpoint.amnezia)
        assertEquals(4, awg.jc)
        assertEquals(32, awg.s4)
        assertEquals("400-410", awg.h4)
        assertEquals("<b 0x05>", awg.i5)
        assertEquals(key, awg.header_protection_key)
        assertEquals("1-2", awg.content_padding_addition)
        assertEquals("120", awg.rekey_after_time)
        assertEquals("5", awg.rekey_timeout)
        assertEquals("180", awg.reject_after_time)
        assertEquals("10", awg.keepalive_timeout)
        assertEquals("18", awg.max_handshake_attempts)
        assertEquals(true, awg.random_trailers)
        assertEquals(true, awg.disable_cookies)
    }

    @Test fun awgReservedIsIgnoredAndAutoMtuIsExportedAsNumeric() {
        val result = WireGuardConf.parseWithWarnings(conf("S4 = 32", "Reserved = 1, 2, 3"))
        assertTrue(result.bean.isAmnezia)
        assertTrue(result.bean.reserved.isBlank())
        assertTrue(result.warnings.any { it.contains("Reserved") })
        result.bean.mtu = 0
        val expected = effectiveWireGuardMtu(result.bean)
        val text = WireGuardConf.export(result.bean)
        assertFalse(text.contains("Reserved ="))
        assertEquals(expected, WireGuardConf.parse(text).mtu)
    }
}
