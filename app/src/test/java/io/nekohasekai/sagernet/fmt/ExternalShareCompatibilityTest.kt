package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria2
import io.nekohasekai.sagernet.fmt.hysteria.toUri
import io.nekohasekai.sagernet.fmt.trojan.parseTrojan
import io.nekohasekai.sagernet.fmt.v2ray.*
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/** Fixtures derived from field conventions in v2rayNG FmtBase/VmessFmt/Hysteria2Fmt
 * and Throne VLESS URI serializers. No real account credentials.
 */
class ExternalShareCompatibilityTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val vless = "vless://$id@example.org:443?security=tls&type=tcp"

    @Test fun tlsVerificationAliasesAndConflicts() {
        for (key in listOf("insecure", "allowInsecure", "allow_insecure")) {
            assertTrue(parseV2Ray("$vless&$key=1").allowInsecure)
            assertFalse(parseV2Ray("$vless&$key=0").allowInsecure)
        }
        assertTrue(runCatching { parseV2Ray("$vless&insecure=1&allowInsecure=0") }.isFailure)
        assertTrue(runCatching { parseTrojan("trojan://test@example.org:443?security=tls&insecure=0&allowInsecure=1") }.isFailure)
    }

    @Test fun vmessInsecureAndKcpSeedPath() {
        val json = """{"v":"2","ps":"Fixture","add":"example.org","port":"443","id":"$id","aid":"0","scy":"auto","net":"kcp","type":"none","path":"fixture-seed","tls":"tls","insecure":"1"}"""
        val bean = parseV2RayN("vmess://" + Base64.getEncoder().encodeToString(json.toByteArray())).apply { initializeDefaultValues() }
        assertTrue(bean.allowInsecure)
        assertEquals("fixture-seed", bean.kcpSeed)
        assertTrue(StandardLinkPolicy.supports(bean))
        val back = parseV2RayN(bean.toV2rayN()).apply { initializeDefaultValues() }
        assertEquals(bean.kcpSeed, back.kcpSeed)
        assertEquals(bean.allowInsecure, back.allowInsecure)
    }

    @Test fun explicitDisabledPacketEncodingForThrone() {
        val source = parseV2Ray("$vless&packetEncoding=none").apply { initializeDefaultValues() }
        assertEquals(0, source.packetEncoding.toInt())
        assertTrue(source.toUriVMessVLESSTrojan(false).contains("packetEncoding=none"))
        assertEquals(0, parseV2Ray(source.toUriVMessVLESSTrojan(false)).packetEncoding.toInt())
    }

    @Test fun hysteria2GeckoPacketRange() {
        val uri = "hy2://fixture@example.org:443?obfs=gecko&obfs-password=mask&minPacketSize=512&maxPacketSize=1200"
        val bean = parseHysteria2(uri).apply { initializeDefaultValues() }
        assertEquals("512", bean.hy2GeckoMin)
        assertEquals("1200", bean.hy2GeckoMax)
        assertTrue(StandardLinkPolicy.supports(bean))
        val back = parseHysteria2(bean.toUri()).apply { initializeDefaultValues() }
        assertEquals(bean.hy2GeckoMin, back.hy2GeckoMin)
        assertEquals(bean.hy2GeckoMax, back.hy2GeckoMax)
        assertTrue(runCatching { parseHysteria2(uri.replace("1200", "200")) }.isFailure)
    }
}
