package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.fmt.http.parseHttp
import io.nekohasekai.sagernet.fmt.http.toUri
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.shadowsocks.toUri
import io.nekohasekai.sagernet.fmt.socks.parseSOCKS
import io.nekohasekai.sagernet.fmt.socks.toUri
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class SimpleProxyLinkAuditTest {
    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(text.toByteArray(Charsets.UTF_8))

    @Test fun shadowsocksLegacyAndSip002PreserveRawSecrets() {
        val secret = "p@ss:/?#%+é"
        val method = "aes-256-gcm"
        for (link in listOf("ss://" + b64("$method:$secret@example.org:8388") + "#Fixture",
            "ss://" + b64("$method:$secret") + "@example.org:8388#Fixture")) {
            val bean = parseShadowsocks(link).apply { initializeDefaultValues() }
            assertEquals(method, bean.method)
            assertEquals(secret, bean.password)
            assertEquals("example.org", bean.serverAddress)
            assertEquals(8388, bean.serverPort.toInt())
            assertEquals(secret, parseShadowsocks(bean.toUri()).password)
        }
        for (link in listOf("ss://" + b64("missing-separator") + "@example.org:8388",
            "ss://" + b64("aes-256-gcm:pass") + "@example.org:8388?plugin=one&plugin=two")) {
            assertTrue(runCatching { parseShadowsocks(link) }.isFailure)
        }
    }

    @Test fun socksLegacyAuthorityAndStandardCredentials() {
        val bean = parseSOCKS("socks://" + b64("user:p%40ss@example.org:1080") + "#Fixture")
            .apply { initializeDefaultValues() }
        assertEquals("user", bean.username)
        assertEquals("p@ss", bean.password)
        assertEquals("Fixture", bean.name)
        assertEquals("example.org", bean.serverAddress)
        assertEquals(1080, bean.serverPort.toInt())
        assertEquals("p@ss", parseSOCKS(bean.toUri()).password)
        assertTrue(runCatching { parseSOCKS("socks4://user:pass@example.org:1080") }.isFailure)
        assertTrue(runCatching { parseSOCKS("socks5://example.org:1080/path") }.isFailure)
    }

    @Test fun legacySocksAcceptsBothBase64AlphabetsAndUserInfo() {
        val authority = "user:p%40ss%2B%25@example.org:1080"
        val bytes = authority.toByteArray(Charsets.UTF_8)
        for (encoded in listOf(Base64.getEncoder().encodeToString(bytes), b64(authority))) {
            val bean = parseSOCKS("socks://$encoded#Fixture").apply { initializeDefaultValues() }
            assertEquals("user", bean.username)
            assertEquals("p@ss+%", bean.password)
            assertEquals("example.org", bean.serverAddress)
            assertEquals(1080, bean.serverPort.toInt())
        }
        val auth = b64("user:p@ss:+%")
        val legacy = parseSOCKS("socks://$auth@example.org:1080")
        assertEquals("user", legacy.username)
        assertEquals("p@ss:+%", legacy.password)
        val ambiguous = parseSOCKS("socks5://ordinary@example.org:1080").apply { initializeDefaultValues() }
        ambiguous.username = auth
        assertFalse(StandardLinkPolicy.supports(ambiguous))
        ambiguous.username = "ordinary"
        assertTrue(StandardLinkPolicy.supports(ambiguous))
    }

    @Test fun httpsVerificationAliasesAndConflicts() {
        val uri = "https://user:p%40ss@example.org:8443"
        for (key in listOf("insecure", "allowInsecure", "allow_insecure")) {
            val bean = parseHttp("$uri?$key=true&sni=cdn.example.org").apply { initializeDefaultValues() }
            assertTrue(bean.allowInsecure)
            assertEquals("p@ss", bean.password)
            assertEquals("cdn.example.org", bean.sni)
            assertTrue(parseHttp(bean.toUri()).allowInsecure)
        }
        for (query in listOf("insecure=1&allowInsecure=0", "sni=one&sni=two", "insecure=invalid"))
            assertTrue(runCatching { parseHttp("$uri?$query") }.isFailure)
    }
}
