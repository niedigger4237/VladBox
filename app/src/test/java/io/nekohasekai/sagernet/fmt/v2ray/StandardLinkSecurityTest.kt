package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan.parseTrojan
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class StandardLinkSecurityTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val vless = "vless://$id@example.org:443"
    private fun vmess(json: String): String =
        "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))

    @Test fun realityWithoutPublicKeyIsRejected() {
        for (link in listOf("$vless?security=reality", "$vless?security=reality&pbk=")) {
            assertEquals("Missing REALITY public key", runCatching { parseV2Ray(link) }.exceptionOrNull()?.message)
        }
        assertEquals("Missing REALITY public key", runCatching {
            parseTrojan("trojan://fixture@example.org:443?security=reality")
        }.exceptionOrNull()?.message)
        val link = vmess("""{"add":"example.org","port":"443","id":"$id","net":"tcp","tls":"reality"}""")
        assertEquals("Missing REALITY public key", runCatching { parseV2Ray(link) }.exceptionOrNull()?.message)
    }

    @Test fun explicitPlainTrojanRoundTrip() {
        val source = TrojanBean().apply {
            serverAddress = "example.org"; serverPort = 443; password = "fixture"
            name = "Plain Trojan"; security = "none"; initializeDefaultValues()
        }
        val link = source.toUriVMessVLESSTrojan(true)
        assertTrue(link.contains("security=none"))
        val restored = parseTrojan(link).apply { initializeDefaultValues() }
        assertEquals(source.security, restored.security)
        assertEquals(source.password, restored.password)
        assertEquals(source.name, restored.name)
        assertEquals("tls", parseTrojan("trojan://fixture@example.org:443").security)
    }

    @Test fun validRealityAndRawAliasesRemainSupported() {
        val source = parseV2Ray("$vless?security=reality&pbk=test-key&sid=abcd&fp=firefox&type=raw").apply { initializeDefaultValues() }
        val restored = parseV2Ray(source.toUriVMessVLESSTrojan(false)).apply { initializeDefaultValues() }
        assertEquals("tls", restored.security)
        assertEquals("tcp", restored.type)
        assertEquals(source.realityPubKey, restored.realityPubKey)
        assertEquals(source.realityShortId, restored.realityShortId)
        assertEquals(source.utlsFingerprint, restored.utlsFingerprint)
        val raw = vmess("""{"add":"example.org","port":"443","id":"$id","net":"raw","tls":"tls"}""")
        assertEquals("tcp", parseV2Ray(raw).type)
    }

    @Test fun rejectsAmbiguousDuckSoftParameters() {
        for (query in listOf(
            "security=tls&security=none",
            "security=reality&pbk=one&pbk=two",
            "security=reality&pbk=fixture&support-x25519mlkem768=true&support_x25519mlkem768=false",
            "type=ws&ed=bad",
            "type=ws&ed=-1",
            "packetEncoding=unknown"
        )) assertTrue(query, runCatching { parseV2Ray("$vless?$query") }.isFailure)
        val bean = parseV2Ray("$vless?security=reality&pbk=fixture&pbk=fixture&supportX25519MLKEM768=true")
            .apply { initializeDefaultValues() }
        assertEquals("fixture", bean.realityPubKey)
        assertEquals("enabled", bean.effectiveRealityHybridMode())
        assertTrue(runCatching {
            parseTrojan("trojan://fixture@example.org:443?security=tls&security=none")
        }.isFailure)
    }

    @Test fun rejectsInvalidVmessNumericAndSecurityFields() {
        val base = org.json.JSONObject().put("add", "example.org").put("port", "443")
            .put("id", id).put("net", "tcp").put("tls", "tls")
        for ((field, value) in listOf("port" to "bad", "port" to "65536", "aid" to "-1",
            "aid" to "bad", "ed" to -1, "packetEncoding" to "unknown", "insecure" to "unknown")) {
            val invalid = org.json.JSONObject(base.toString()).put(field, value)
            assertTrue(field, runCatching { parseV2Ray(vmess(invalid.toString())) }.isFailure)
        }
        val normal = parseV2Ray(vmess(base.toString())).apply { initializeDefaultValues() } as VMessBean
        assertEquals(443, normal.serverPort.toInt())
        assertEquals(0, normal.alterId.toInt())
    }

    @Test fun vmessJsonRoundTripUsesPortableBase64() {
        val source = VMessBean().apply {
            serverAddress = "example.org"; serverPort = 443; uuid = id; alterId = 0
            name = "VMess — проверка"; type = "ws"; host = "cdn.example.org"; path = "/fixture"
            security = "tls"; sni = "tls.example.org"; utlsFingerprint = "firefox"; initializeDefaultValues()
        }
        val restored = parseV2Ray(source.toV2rayN()).apply { initializeDefaultValues() } as VMessBean
        assertEquals(source.name, restored.name)
        assertEquals(source.uuid, restored.uuid)
        assertEquals(source.type, restored.type)
        assertEquals(source.host, restored.host)
        assertEquals(source.path, restored.path)
        assertEquals(source.security, restored.security)
        assertEquals(source.sni, restored.sni)
        assertEquals(source.utlsFingerprint, restored.utlsFingerprint)
    }
}
