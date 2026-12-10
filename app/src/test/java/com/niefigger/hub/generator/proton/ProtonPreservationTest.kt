package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.bouncycastle.util.encoders.Base64

class ProtonPreservationTest {
    private val privateKey = "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc="
    private val publicKey = "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg="
    private val psk = "CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="
    private val original = """
        [Interface]
        PrivateKey = $privateKey
        Address = 10.2.0.2/32
        DNS = 10.2.0.1
        MTU = 1340
        [Peer]
        PublicKey = $publicKey
        PresharedKey = $psk
        AllowedIPs = 0.0.0.0/0
        Endpoint = 192.0.2.1:1224
        PersistentKeepalive = 17
    """.trimIndent()
    private fun parse(text: String = original) = ProtonParser.parse(ProtonParser.Source("test.conf", text))
    private fun options() = ProtonConfExporter.Options(defaultI1 = "<b 0x01020304>")

    @Test fun preservesSourceParametersInAllFormats() {
        val p = parse()
        assertEquals(1224, p.port)
        assertEquals(1340, p.mtu)
        assertEquals(17, p.keepalive)
        for (format in listOf(ProtonConfExporter.Format.AWG, ProtonConfExporter.Format.WIRESOCK)) {
            val text = ProtonConfExporter.export(p, options().copy(format = format)).text
            assertTrue(text.contains("PrivateKey = $privateKey"))
            assertTrue(text.contains("PublicKey = $publicKey"))
            assertTrue(text.contains("PresharedKey = $psk"))
            assertTrue(text.contains("Endpoint = 192.0.2.1:1224"))
            assertTrue(text.contains("MTU = 1340"))
            assertTrue(text.contains("PersistentKeepalive = 17"))
        }
        val yaml = ProtonStructuredExporter.clash(listOf(p), options().copy(format = ProtonConfExporter.Format.CLASH)).text
        assertTrue(yaml.contains("private-key: \"$privateKey\""))
        assertTrue(yaml.contains("public-key: \"$publicKey\""))
        assertTrue(yaml.contains("pre-shared-key: \"$psk\""))
        assertTrue(yaml.contains("port: 1224"))
        assertTrue(yaml.contains("mtu: 1340"))
        assertTrue(yaml.contains("persistent-keepalive: 17"))
        val wg = JSONObject(ProtonStructuredExporter.xray(p, options().copy(format = ProtonConfExporter.Format.XRAY), 0).text)
            .getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings")
        val peer = wg.getJSONArray("peers").getJSONObject(0)
        assertEquals(privateKey, wg.getString("secretKey"))
        assertEquals(publicKey, peer.getString("publicKey"))
        assertEquals(psk, peer.getString("preSharedKey"))
        assertEquals("192.0.2.1:1224", peer.getString("endpoint"))
        assertEquals(1340, wg.getInt("mtu"))
        assertEquals(17, peer.getInt("keepAlive"))
    }

    @Test fun explicitOverridesWinAndZeroDisablesKeepalive() {
        val p = parse()
        val o = options().copy(port = 443, mtu = 1280, keepalive = 0)
        val text = ProtonConfExporter.export(p, o).text
        assertTrue(text.contains("Endpoint = 192.0.2.1:443"))
        assertTrue(text.contains("MTU = 1280"))
        assertTrue(text.contains("PersistentKeepalive = 0"))
        val yaml = ProtonStructuredExporter.clash(listOf(p), o).text
        assertTrue(yaml.contains("port: 443"))
        assertTrue(yaml.contains("mtu: 1280"))
        assertTrue(yaml.contains("persistent-keepalive: 0"))
        val wg = JSONObject(ProtonStructuredExporter.xray(p, o, 0).text)
            .getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings")
        val peer = wg.getJSONArray("peers").getJSONObject(0)
        assertEquals(1280, wg.getInt("mtu"))
        assertEquals("192.0.2.1:443", peer.getString("endpoint"))
        assertEquals(0, peer.getInt("keepAlive"))
    }

    @Test fun absentOptionalFieldsAreNotInventedExceptMtuFallback() {
        val p = parse(original.replace("MTU = 1340", "").replace("PersistentKeepalive = 17", "")
            .replace("PresharedKey = $psk", ""))
        assertNull(p.mtu)
        assertNull(p.keepalive)
        assertNull(p.presharedKey)
        val out = ProtonConfExporter.export(p, options()).text
        assertTrue(out.contains("MTU = 1420"))
        assertFalse(out.contains("PersistentKeepalive"))
        assertFalse(out.contains("PresharedKey"))
    }

    @Test fun rejectsInvalidKeysAndNumbersWithoutLeakingValues() {
        val zero = Base64.toBase64String(ByteArray(32))
        for (bad in listOf("not-a-key", privateKey.dropLast(1), zero, privateKey.replaceRange(0, 1, " "))) {
            try {
                parse(original.replace("PrivateKey = $privateKey", "PrivateKey = $bad"))
                fail("Invalid key accepted")
            } catch (e: IllegalArgumentException) {
                assertEquals("Invalid PrivateKey", e.message)
            }
        }
        for ((before, after) in listOf(
            "PublicKey = $publicKey" to "PublicKey = invalid",
            "PresharedKey = $psk" to "PresharedKey = invalid",
            "MTU = 1340" to "MTU = 65536",
            "PersistentKeepalive = 17" to "PersistentKeepalive = -1")) {
            try {
                parse(original.replace(before, after))
                fail("Invalid parameter accepted")
            } catch (e: IllegalArgumentException) {
                assertFalse(e.message.orEmpty().contains(privateKey))
            }
        }
        assertEquals(zero, parse(original.replace(psk, zero)).presharedKey)
    }

    @Test fun debugStringsDoNotExposeConfigurationSecrets() {
        val source = ProtonParser.Source("test.conf", original)
        val p = parse()
        for (text in listOf(source.toString(), p.toString(), ProtonConfExporter.export(p, options()).toString())) {
            assertFalse(text.contains(privateKey))
            assertFalse(text.contains(psk))
        }
    }
}
