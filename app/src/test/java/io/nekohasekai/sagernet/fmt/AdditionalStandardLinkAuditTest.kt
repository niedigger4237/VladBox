package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.fmt.mieru.parseMieruSimple
import io.nekohasekai.sagernet.fmt.mieru.toUri
import io.nekohasekai.sagernet.fmt.trojan_go.parseTrojanGo
import io.nekohasekai.sagernet.fmt.trojan_go.toUri
import moe.matsuri.nb4a.proxy.anytls.parseAnytls
import moe.matsuri.nb4a.proxy.anytls.toUri
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class AdditionalStandardLinkAuditTest {
    @Test fun anyTlsRealityAndPinsRoundTrip() {
        val pin = Base64.getEncoder().encodeToString(ByteArray(32))
        val uri = "anytls://p%3A%40ss@example.org:443"
        val bean = parseAnytls("$uri?sni=cdn.example.org&pbk=fixture&sid=abcd&fp=firefox&pinSHA256=$pin&allow_insecure=1")
            .apply { initializeDefaultValues() }
        val back = parseAnytls(bean.toUri()).apply { initializeDefaultValues() }
        assertEquals("p:@ss", back.password)
        assertEquals("firefox", back.utlsFingerprint)
        assertEquals(bean.tlsExtras, back.tlsExtras)
        assertTrue(back.allowInsecure)
        for (query in listOf("sid=abcd", "pbk=fixture", "pinSHA256=bad", "sni=a&sni=b",
            "insecure=1&allowInsecure=0")) {
            assertTrue(query, runCatching { parseAnytls("$uri?$query") }.isFailure)
        }
        assertTrue(runCatching { parseAnytls("anytls://user:pass@example.org:443") }.isFailure)
    }

    @Test fun mieruRejectsConflictingPortAndMetadata() {
        val uri = "mierus://user:p%40ss@example.org"
        val options = "profile=Test&port=8443&protocol=UDP&mtu=1300"
        val bean = parseMieruSimple("$uri:8443?$options")
        assertEquals(8443, parseMieruSimple(bean.toUri()).serverPort.toInt())
        assertEquals("p@ss", bean.password)
        assertTrue(runCatching { parseMieruSimple("$uri:443?$options") }.isFailure)
        assertTrue(runCatching { parseMieruSimple("$uri?$options&mtu=1200") }.isFailure)
        assertTrue(runCatching { parseMieruSimple("$uri?$options&profile=Other") }.isFailure)
    }

    @Test fun trojanGoPreservesEncryptedWebSocketAndTlsFlags() {
        val uri = "trojan-go://p%3A%40ss@example.org:443"
        val bean = parseTrojanGo("$uri?type=ws&path=%2Fws&encryption=ss%3Baes-256-gcm%3Asecret%3Aextra&insecure=1")
        val back = parseTrojanGo(bean.toUri())
        assertEquals("p:@ss", back.password)
        assertEquals("ss;aes-256-gcm:secret:extra", back.encryption)
        assertEquals("/ws", back.path)
        assertTrue(back.allowInsecure)
        for (query in listOf("type=grpc", "type=ws&path=invalid", "encryption=unknown",
            "encryption=ss%3Baes-256-gcm", "insecure=1&allowInsecure=0", "type=ws&type=original")) {
            assertTrue(query, runCatching { parseTrojanGo("$uri?$query") }.isFailure)
        }
    }
}
