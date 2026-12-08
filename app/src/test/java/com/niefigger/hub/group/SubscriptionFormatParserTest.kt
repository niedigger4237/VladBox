package com.niefigger.hub.group

import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.ktx.SubscriptionFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SubscriptionFormatParserTest {
    private val vless = "vless://00000000-0000-4000-8000-000000000001@example.org:443?type=tcp&security=tls#Fixture"
    private val xray = """{"protocol":"vless","settings":{"address":"example.org","port":443,"id":"00000000-0000-4000-8000-000000000001"}}"""

    @Test fun bomAndPlainLinksKeepCompatibilityEntryPoints() = runBlocking {
        val input = " \uFEFF" + vless + "\r\nsocks5://user:pass@example.net:1080#SOCKS"
        val direct = requireNotNull(SubscriptionFormatParser.parseRaw(input))
        val public = requireNotNull(RawUpdater.parseRaw(input))
        assertEquals(listOf("Fixture", "SOCKS"), direct.map { it.name })
        assertEquals(direct.map { it.serverAddress }, public.map { it.serverAddress })
        assertEquals(direct.map { it.name }, public.map { it.name })
    }

    @Test fun xrayRecognitionAndFailureRetainCallbackBoundary() = runBlocking {
        var profiles = 0
        val result = RawUpdater.parseRaw(xray, "Fixture.json", onXrayProfiles = { profiles++ })
        assertTrue(requireNotNull(result).single() is VMessBean)
        assertEquals(1, profiles)
        assertTrue(runCatching {
            RawUpdater.parseRaw(xray + " trailing", onXrayProfiles = { profiles++ })
        }.isFailure)
        assertEquals(1, profiles)
        assertTrue(runCatching { RawUpdater.parseRaw("vless://example.org:443") }.isFailure)
    }

    @Test fun wireGuardAndAwgKeepIniFieldsAndFilename() = runBlocking {
        val privateKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
        val peerKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })
        val conf = """
            [Interface]
            PrivateKey = $privateKey
            Address = 10.0.0.2/32
            S4 = 32
            [Peer]
            PublicKey = $peerKey
            Endpoint = example.org:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        val bean = requireNotNull(RawUpdater.parseRaw(conf, "AWG fixture.conf")).single() as WireGuardBean
        assertEquals("AWG fixture", bean.name)
        assertTrue(bean.isAmnezia)
        assertEquals(32, bean.awgS4.toInt())
        assertEquals("example.org", bean.serverAddress)
        assertEquals(51820, bean.serverPort.toInt())
        assertEquals(bean.awgS4, RawUpdater.parseWireGuard(conf).single().awgS4)
    }

    @Test fun bundleAdmissionAndSubscriptionExceptionsRemainExplicit() = runBlocking {
        val failure = runCatching { RawUpdater.parseRaw("sn://bundle?invalid") }.exceptionOrNull()
        assertEquals("SN chain bundles require managed profile import", failure?.message)
        val mixed = runCatching { RawUpdater.parseRaw(vless + "\nsn://bundle?invalid") }.exceptionOrNull()
        assertEquals("Import SN chain bundles separately", mixed?.message)
        val subscription = runCatching {
            RawUpdater.parseRaw("clash://install-config?url=https%3A%2F%2Fexample.org%2Fsub")
        }.exceptionOrNull()
        assertTrue(subscription is SubscriptionFoundException)
    }
}
