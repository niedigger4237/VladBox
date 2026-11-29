package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ClipboardLinksImportTest {
    private val links = listOf(
        "socks5://user:pass@example.org:1080#SOCKS",
        "https://user:pass@example.org:443#HTTP",
        "trojan://test@example.org:443?security=tls#Trojan",
        "hysteria2://test@example.org:443?sni=example.org#Hysteria",
        "hy2://test@example.org:443#HY2",
        "naive+https://user:pass@example.org:443#Naive",
        "vless://00000000-0000-4000-8000-000000000001@example.org:443?security=tls&type=tcp#VLESS"
    )

    @Test fun plainLinksReachProtocolParsers() = runBlocking {
        for (link in links) {
            val bean = RawUpdater.parseRaw(link)!!.single()
            assertEquals(link, "example.org", bean.serverAddress)
            assertEquals(link, link.substringAfterLast('#'), bean.name)
        }
    }

    @Test fun mixedLinksWithBomAndWindowsLineEndings() = runBlocking {
        val beans = RawUpdater.parseRaw("\uFEFF" + links.joinToString("\r\n"))!!
        assertEquals(links.map { it.substringAfterLast('#') }, beans.map { it.name })
    }

    @Test fun subscriptionLinkStillPropagates() = runBlocking {
        val result = runCatching { RawUpdater.parseRaw("clash://install-config?url=https%3A%2F%2Fexample.org%2Fsub") }
        assertTrue(result.exceptionOrNull() is SubscriptionFoundException)
    }
}
