package io.nekohasekai.sagernet.fmt.v2ray

import org.junit.Assert.*
import org.junit.Test

class XrayJsonExportTest {
    private fun bean() = VMessBean().apply {
        alterId = -1
        serverAddress = "example.org"
        serverPort = 443
        uuid = "00000000-0000-4000-8000-000000000001"
        type = "xhttp"
        security = "tls"
        sni = "example.net"
        realityPubKey = "test-key"
        realityShortId = "abcd"
        utlsFingerprint = "firefox"
        path = "/"
        xhttpMode = "stream-one"
        xhttpExtra = """{"x_padding_bytes":"100-1000","xmux":{"max_concurrency":"8-16"}}"""
        initializeDefaultValues()
    }

    @Test fun exportsPortableRealityXhttpAndReimports() {
        val original = bean()
        val json = XrayJsonExport.build(original)
        val outbound = json.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", outbound.getString("protocol"))
        assertEquals(original.uuid, outbound.getJSONObject("settings").getString("id"))
        val stream = outbound.getJSONObject("streamSettings")
        assertEquals("xhttp", stream.getString("network"))
        assertEquals("reality", stream.getString("security"))
        assertEquals(original.realityPubKey, stream.getJSONObject("realitySettings").getString("password"))
        assertEquals("100-1000", stream.getJSONObject("xhttpSettings").getJSONObject("extra").getString("xPaddingBytes"))
        assertEquals(original.displayName(), json.getString("remarks"))
        assertEquals("AsIs", json.getJSONObject("routing").getString("domainStrategy"))
        assertEquals(0, json.getJSONObject("routing").getJSONArray("rules").length())
        assertEquals(2, json.getJSONArray("inbounds").length())
        assertEquals(1, json.getJSONArray("outbounds").length())
        assertFalse(json.has("route"))
        assertFalse(json.has("dns"))
        assertFalse(json.toString().contains("/data/user/"))
        val imported = XrayJsonImport.parse(json).single() as VMessBean
        assertEquals(original.uuid, imported.uuid)
        assertEquals(original.realityPubKey, imported.realityPubKey)
        assertEquals(original.xhttpMode, imported.xhttpMode)
        assertEquals(original.path, imported.path)
    }

    @Test fun rejectsNonPortableOptions() {
        assertTrue(runCatching { XrayJsonExport.build(bean().apply { xhttpExtra = """{"cwnd":10}""" }) }.isFailure)
        assertTrue(runCatching { XrayJsonExport.build(bean().apply { realityHybridMode = "disabled" }) }.isFailure)
        assertTrue(runCatching { XrayJsonExport.build(bean().apply { customOutboundJson = "{}" }) }.isFailure)
    }
}
