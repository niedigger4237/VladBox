package io.nekohasekai.sagernet.fmt.wireguard

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.Gson
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.SnPayload
import io.nekohasekai.sagernet.fmt.parseUniversal
import io.nekohasekai.sagernet.fmt.toUniversalLink
import java.io.ByteArrayOutputStream
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class WireGuardSnMigrationTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val peer = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })
    private val extraPeers = """[{"address":"peer.example.org","port":51821,"public_key":"$peer","allowed_ips":["10.10.0.0/16"],"persistent_keepalive_interval":0}]"""
    private val dialer = """{"connect_timeout":"5s","routing_mark":"0x1234"}"""

    /** Independent fixtures for the historical layouts accepted by the reader.
     * Do not obtain them by truncating current serialize() output. */
    private fun historical(version: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ByteBufferOutput(out).use { b ->
            b.writeInt(version)
            b.writeString("example.org"); b.writeInt(51820)
            b.writeString("10.0.0.2/32"); b.writeString(key)
            b.writeString(peer); b.writeString(""); b.writeInt(0)
            b.writeString("AQL/")
            if (version >= 3) {
                listOf(4, 40, 70, 12, 13, 14, 32).forEach { b.writeInt(it) }
                listOf("100-110", "200-210", "300-310", "400-410",
                    "<b 0x01>", "<b 0x02>", "<b 0x03>", "<b 0x04>", "<b 0x05>").forEach { b.writeString(it) }
            }
            if (version >= 4) {
                listOf(key, "10-20", "120", "5", "180", "10", "90").forEach { b.writeString(it) }
                b.writeBoolean(true); b.writeBoolean(true)
            }
            if (version >= 5) {
                b.writeInt(0); b.writeBoolean(true); b.writeInt(2); b.writeString("30s")
            }
            if (version >= 6) {
                b.writeString("wgfixture"); b.writeInt(51822)
                b.writeString("endpoint_independent"); b.writeString("address_dependent")
                b.writeInt(128); b.writeInt(32); b.writeBoolean(true)
                b.writeString("10.0.0.0/8"); b.writeString(extraPeers)
            }
            if (version >= 7) b.writeString(dialer)
            b.writeInt(1); b.writeString("Legacy WG"); b.writeString(""); b.writeString("")
        }
        return out.toByteArray()
    }

    @Test fun historicalLayoutsKeepValuesAndInitializeOnlyMissingFields() {
        val defaults = WireGuardBean().apply { initializeDefaultValues() }
        for (version in 0..7) {
            val bytes = historical(version)
            for (link in listOf("sn://wg:" + Base64.getEncoder().encodeToString(bytes),
                "sn://wg?" + SnPayload.encode(bytes))) {
                val bean = parseUniversal(link) as WireGuardBean
                assertEquals("example.org", bean.serverAddress)
                assertEquals("Legacy WG", bean.name)
                assertEquals(key, bean.privateKey)
                assertEquals(peer, bean.peerPublicKey)
                assertEquals(0, bean.mtu.toInt())
                assertEquals("AQL/", bean.reserved)
                assertEquals(version >= 3, bean.isAmnezia)
                assertEquals(version >= 4, bean.is31)
                assertEquals(if (version >= 3) 32 else 0, bean.awgS4.toInt())
                assertEquals(if (version >= 3) "400-410" else "", bean.awgH4)
                assertEquals(if (version >= 3) "<b 0x05>" else "", bean.awgI5)
                assertEquals(if (version >= 4) key else "", bean.awgHpk)
                assertEquals(if (version >= 4) "5" else "", bean.awgRekeyTimeout)
                assertEquals(version >= 4, bean.awgRandomTrailers)
                assertEquals(if (version >= 5) 0 else defaults.persistentKeepalive.toInt(), bean.persistentKeepalive.toInt())
                assertEquals(if (version >= 5) 2 else 0, bean.workers.toInt())
                assertEquals(if (version >= 6) 51822 else 0, bean.wgListenPort.toInt())
                assertEquals(if (version >= 6) "10.0.0.0/8" else defaults.wgAllowedIps, bean.wgAllowedIps)
                assertEquals(if (version >= 6) extraPeers else "", bean.wgExtraPeers)
                assertEquals(if (version >= 7) dialer else "", bean.wgDialer)
                assertEquals(bean.toUniversalLink(), parseUniversal(bean.toUniversalLink()).toUniversalLink())
            }
        }
    }

    private fun plain() = WireGuardBean().apply {
        initializeDefaultValues()
        serverAddress = "example.org"; serverPort = 51820
        localAddress = "10.0.0.2/32,fd00::2/128"
        privateKey = key; peerPublicKey = peer
        mtu = 0; persistentKeepalive = 0
    }

    private fun endpoint(bean: WireGuardBean) =
        JsonParser.parseString(Gson().toJson(buildSingBoxEndpointWireguardBean(bean, fastHandshakeRetry = true).asMap()))

    @Test fun snKeepsEffectiveEndpointForPlainAndAwgVariants() {
        val warp = plain().apply { reserved = "AQL/" }
        val multi = plain().apply {
            wgAllowedIps = "0.0.0.0/0"; wgExtraPeers = extraPeers
            wgDialer = dialer; wgListenPort = 51822
        }
        val awg1 = plain().apply {
            awgJc = 4; awgJmin = 40; awgJmax = 70
            awgS1 = 12; awgS2 = 13
            awgH1 = "100"; awgH2 = "200"; awgH3 = "300"; awgH4 = "400"
        }
        val awg2 = awg1.clone().apply {
            awgS3 = 14; awgS4 = 32
            awgH1 = "100-110"; awgH2 = "200-210"
            awgI1 = "<b 0x01>"; awgI5 = "<b 0x05>"
        }
        val awg31 = awg2.clone().apply {
            awgHpk = key; awgCpa = "10-20"; awgRekeyTimeout = "5"
            awgRandomTrailers = true; awgDisableCookies = true
            // Legacy stored field must not become a runtime AWG option.
            reserved = "AQL/"
        }
        for (source in listOf(warp, multi, awg1, awg2, awg31)) {
            val restored = parseUniversal(source.toUniversalLink()) as WireGuardBean
            assertEquals(source.isAmnezia, restored.isAmnezia)
            assertEquals(source.is31, restored.is31)
            assertEquals(0, restored.mtu.toInt())
            assertEquals(0, restored.persistentKeepalive.toInt())
            assertEquals(endpoint(source), endpoint(restored))
            if (restored.isAmnezia) assertNull(buildSingBoxEndpointWireguardBean(restored).peers.first().reserved)
        }
        assertEquals(listOf(1, 2, 255), buildSingBoxEndpointWireguardBean(
            parseUniversal(warp.toUniversalLink()) as WireGuardBean).peers.first().reserved)
        assertEquals(1376, effectiveWireGuardMtu(parseUniversal(awg2.toUniversalLink()) as WireGuardBean))
        assertEquals(2, buildSingBoxEndpointWireguardBean(parseUniversal(multi.toUniversalLink()) as WireGuardBean).peers.size)
    }
}
