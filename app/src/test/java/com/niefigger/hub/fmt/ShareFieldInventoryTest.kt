package com.niefigger.hub.fmt

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.v2ray.XrayJsonExport
import java.lang.reflect.Modifier
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/** Compare source fields directly, not only serialized bytes: a missing
 * field in both serializer and deserializer would otherwise pass. */
class ShareFieldInventoryTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })

    @Test fun allWireGuardFieldsHaveIndependentSnRoundTripCoverage() {
        val source = WireGuardBean().apply {
            initializeDefaultValues()
            serverAddress = "example.org"; serverPort = 51820; name = "Full AWG fixture"
            customOutboundJson = """{"fixture":true}"""
            customConfigJson = """{"fixture":1}"""
            localAddress = "10.0.0.2/32,fd00::2/128"
            privateKey = key; peerPublicKey = key; peerPreSharedKey = key
            mtu = 0; reserved = "1,2,3"
            awgJc = 4; awgJmin = 40; awgJmax = 70
            awgS1 = 11; awgS2 = 12; awgS3 = 13; awgS4 = 14
            awgH1 = "100-110"; awgH2 = "200-210"; awgH3 = "300-310"; awgH4 = "400-410"
            awgIp = "quic"; awgId = "fixture.example"; awgIb = "firefox"
            awgI1 = "<b 0x01>"; awgI2 = "<b 0x02>"; awgI3 = "<b 0x03>"
            awgI4 = "<b 0x04>"; awgI5 = "<b 0x05>"
            awgHpk = "fixture"; awgCpa = "fixture"
            awgRekeyAfter = "120"; awgRekeyTimeout = "5"; awgRejectAfter = "180"
            awgKeepaliveTimeout = "10"; awgMaxHandshake = "90"
            awgRandomTrailers = true; awgDisableCookies = true
            persistentKeepalive = 17; system = true; workers = 2; udpTimeout = "30s"
            wgInterfaceName = "wgfixture"; wgListenPort = 51821
            wgUdpMapping = "fixture-mapping"; wgUdpFiltering = "fixture-filtering"
            wgUdpNatMax = 256; wgBuffers = 64; wgDisablePauses = true
            wgAllowedIps = "10.0.0.0/8,::/0"
            wgExtraPeers = """[{"fixture":true}]"""
            wgDialer = """{"tcp_fast_open":true}"""
            wgTransport = "proton_stealth" // Synthetic field inventory, not a runtime configuration.
            wgTcpByeDpiStrategy = "adaptive"
            wgStealthServerName = "fixture.example"
            wgStealthRecordFragment = true
            wgStealthPadding = 128
            wgStealthFragment = true
            wgStealthFingerprint = "chrome_133"
            wgStealthTimeout = 10
        }
        // Synthetic serialization fixture only: not a connectable AWG config.
        val defaults = WireGuardBean().apply { initializeDefaultValues() }
        val restored = parseUniversal(source.toUniversalLink()) as WireGuardBean
        val fields = WireGuardBean::class.java.fields.filter {
            !Modifier.isStatic(it.modifiers) && !Modifier.isTransient(it.modifiers)
        }
        assertTrue(fields.size >= 50)
        for (field in fields) {
            assertNotEquals("Fixture must exercise ${field.name}", field.get(defaults), field.get(source))
            assertEquals("SN must preserve ${field.name}", field.get(source), field.get(restored))
        }
        val entity = ProxyEntity().putBean(source)
        assertFalse(entity.haveStandardLink())
        assertFalse(XrayJsonExport.supports(source))
    }

    @Test fun plainWireGuardUsesSnAndXrayButNotStandardUri() {
        val source = WireGuardBean().apply {
            initializeDefaultValues()
            serverAddress = "example.org"; serverPort = 51820
            privateKey = key; peerPublicKey = key; localAddress = "10.0.0.2/32"
        }
        assertFalse(ProxyEntity().putBean(source).haveStandardLink())
        assertTrue(XrayJsonExport.supports(source, XrayJsonExport.Format.MODERN))
        assertTrue(XrayJsonExport.supports(source, XrayJsonExport.Format.LEGACY))
    }
}
