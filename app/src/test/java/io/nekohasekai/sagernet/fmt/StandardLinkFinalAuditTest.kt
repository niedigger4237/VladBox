package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.parseV2Ray
import io.nekohasekai.sagernet.ktx.linkBuilder
import io.nekohasekai.sagernet.ktx.toLink
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class StandardLinkFinalAuditTest {
    @Test fun authorityPortInsertionDoesNotRewriteQueryOrPath() {
        val source = linkBuilder().host("2001:db8::1").port(443)
            .username("fixture").addPathSegment("path:14514")
            .addQueryParameter("extra", "https://example.org:14514/path")
        val exported = source.toLink("vless")
        assertTrue(exported.startsWith("vless://fixture@[2001:db8::1]:443/"))
        val restored = exported.replaceFirst("vless://", "https://").toHttpUrl()
        assertEquals("path:14514", restored.pathSegments.single())
        assertEquals("https://example.org:14514/path", restored.queryParameter("extra"))
        assertEquals(443, restored.port)
    }

    @Test fun shadowsocksDoesNotRewritePluginOrRemark() {
        val source = parseShadowsocks("ss://YWVzLTI1Ni1nY206Zml4dHVyZQ@example.org:443?plugin=fixture%3Bpath%3D443%2Ftest#443%2Fname")
            .apply { initializeDefaultValues() }
        val restored = parseShadowsocks(ProxyEntity().putBean(source).toStdLink())
            .apply { initializeDefaultValues() }
        assertEquals(source.password, restored.password)
        assertEquals(source.method, restored.method)
        assertEquals(source.plugin, restored.plugin)
        assertEquals(source.name, restored.name)
        assertEquals(source.serverPort, restored.serverPort)
    }

    @Test fun advancedXhttpCannotAdvertiseBrokenStandardExport() {
        val source = parseV2Ray("vless://00000000-0000-4000-8000-000000000001@example.org:443?type=xhttp&security=tls&sni=example.org")
            .apply { initializeDefaultValues() } as VMessBean
        assertTrue(StandardLinkPolicy.supports(source))
        source.xhttpExtra = "not JSON"
        val entity = ProxyEntity().putBean(source)
        assertFalse(entity.haveStandardLink())
        assertTrue(entity.toStdLink(compact = true).startsWith("sn://"))
        assertEquals(source.xhttpExtra, (parseUniversal(entity.toStdLink(compact = true)) as VMessBean).xhttpExtra)
    }

    @Test fun securityCannotSilentlyDowngrade() {
        val uri = "vless://00000000-0000-4000-8000-000000000001@example.org:443"
        for (query in listOf("security=unknown", "security=none&pbk=fixture"))
            assertTrue(runCatching { parseV2Ray("$uri?$query") }.isFailure)
    }
}
