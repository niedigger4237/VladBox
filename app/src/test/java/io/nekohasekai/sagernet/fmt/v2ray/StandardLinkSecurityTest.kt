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
