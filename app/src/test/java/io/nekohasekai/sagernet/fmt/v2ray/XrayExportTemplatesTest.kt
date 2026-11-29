package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayExportTemplatesTest {
    private fun <T : AbstractBean> ready(bean: T): T = bean.apply {
        serverAddress = "example.org"
        serverPort = 443
        name = "Test"
        initializeDefaultValues()
    }

    private fun legacy(bean: AbstractBean): JSONObject =
        XrayJsonExport.build(bean, XrayJsonExport.Format.LEGACY).getJSONArray("outbounds").getJSONObject(0)

    @Test fun vlessRealityXhttpUsesClassicSchema() {
        val bean = ready(VMessBean().apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            type = "xhttp"; security = "tls"; realityPubKey = "test-key"; realityShortId = "abcd"
            sni = "example.net"; path = "/xhttp"; xhttpMode = "stream-one"
            xhttpExtra = """{"x_padding_bytes":"100-1000"}"""
        })
        val modern = XrayJsonExport.build(bean)
        val full = XrayJsonExport.build(bean, XrayJsonExport.Format.LEGACY)
        val proxy = full.getJSONArray("outbounds").getJSONObject(0)
        val settings = proxy.getJSONObject("settings")
        assertFalse(settings.has("address"))
        val server = settings.getJSONArray("vnext").getJSONObject(0)
        assertEquals(bean.serverAddress, server.getString("address"))
        assertEquals(bean.serverPort, server.getInt("port"))
        assertEquals(bean.uuid, server.getJSONArray("users").getJSONObject(0).getString("id"))
        val stream = proxy.getJSONObject("streamSettings")
        assertEquals("xhttp", stream.getString("network"))
        assertEquals(bean.realityPubKey, stream.getJSONObject("realitySettings").getString("publicKey"))
        assertFalse(stream.getJSONObject("realitySettings").has("password"))
        assertEquals("/xhttp", stream.getJSONObject("xhttpSettings").getString("path"))
        assertEquals(bean.uuid, (XrayJsonImport.parse(full).single() as VMessBean).uuid)
        assertEquals(bean.uuid, modern.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings").getString("id"))
        assertEquals(0, full.getJSONObject("routing").getJSONArray("rules").length())
    }

    @Test fun classicProtocolTemplates() {
        val vm = legacy(ready(VMessBean().apply { uuid = "00000000-0000-4000-8000-000000000001" }))
        assertEquals(0, vm.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
            .getJSONArray("users").getJSONObject(0).getInt("alterId"))
        for (bean in listOf(ready(TrojanBean().apply { password = "test" }),
            ready(ShadowsocksBean().apply { password = "test" }))) {
            assertEquals("test", legacy(bean).getJSONObject("settings").getJSONArray("servers")
                .getJSONObject(0).getString("password"))
        }
        for (bean in listOf(ready(SOCKSBean().apply { username = "u"; password = "p" }),
            ready(HttpBean().apply { username = "u"; password = "p" }))) {
            val user = legacy(bean).getJSONObject("settings").getJSONArray("servers")
                .getJSONObject(0).getJSONArray("users").getJSONObject(0)
            assertEquals("u", user.getString("user"))
            assertEquals("p", user.getString("pass"))
        }
        val wg = legacy(ready(WireGuardBean().apply {
            privateKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="; peerPublicKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="; localAddress = "10.0.0.2"
        }))
        assertEquals("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", wg.getJSONObject("settings").getString("secretKey"))
    }

    @Test fun unsupportedLegacyAndFreshTemplates() {
        val hy = ready(HysteriaBean().apply { authPayload = "test"; serverPorts = "443" })
        assertFalse(XrayJsonExport.supports(hy, XrayJsonExport.Format.LEGACY))
        assertTrue(runCatching { legacy(hy) }.isFailure)
        val first = ready(TrojanBean().apply { password = "first" })
        val second = ready(TrojanBean().apply { password = "second" })
        assertEquals("first", legacy(first).getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getString("password"))
        assertEquals("second", legacy(second).getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getString("password"))
        assertTrue(XrayJsonExport.export(first, XrayJsonExport.Format.LEGACY).second.endsWith("-xray-legacy.json"))
        assertTrue(XrayJsonExport.export(first).second.endsWith("-xray-modern.json"))
    }
}
