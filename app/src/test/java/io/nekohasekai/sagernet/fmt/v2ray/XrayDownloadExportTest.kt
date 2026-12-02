package io.nekohasekai.sagernet.fmt.v2ray

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class XrayDownloadExportTest {
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private fun profile(alias: String, conflict: Boolean = false): VMessBean {
        val reality = JSONObject().put(alias, key).put("serverName", "download.example.org")
            .put("shortId", "abcd").put("fingerprint", "firefox")
        if (conflict) reality.put("password", "different-key")
        val download = JSONObject().put("address", "download.example.org").put("port", 443)
            .put("network", "xhttp").put("security", "reality")
            .put("xhttpSettings", JSONObject().put("path", "/download"))
            .put("realitySettings", reality)
        return VMessBean().apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            serverAddress = "example.org"; serverPort = 443
            type = "xhttp"; security = "tls"; sni = "example.org"
            realityPubKey = key; realityShortId = "abcd"
            xhttpMode = "stream-up"; path = "/upload"
            xhttpExtra = JSONObject().put("downloadSettings", download).toString()
            initializeDefaultValues()
        }
    }

    private fun download(json: JSONObject): JSONObject = json.getJSONArray("outbounds").getJSONObject(0)
        .getJSONObject("streamSettings").getJSONObject("xhttpSettings").getJSONObject("extra")
        .getJSONObject("downloadSettings").getJSONObject("realitySettings")

    @Test fun normalizesBothKeyAliasesInModernAndLegacy() {
        for (alias in listOf("publicKey", "password")) {
            val bean = profile(alias)
            val original = bean.xhttpExtra
            val modern = download(XrayJsonExport.build(bean, XrayJsonExport.Format.MODERN))
            assertEquals(key, modern.getString("password"))
            assertFalse(modern.has("publicKey"))
            val legacy = download(XrayJsonExport.build(bean, XrayJsonExport.Format.LEGACY))
            assertEquals(key, legacy.getString("publicKey"))
            assertFalse(legacy.has("password"))
            assertEquals("download.example.org", modern.getString("serverName"))
            assertEquals("abcd", modern.getString("shortId"))
            assertEquals("firefox", legacy.getString("fingerprint"))
            assertEquals(original, bean.xhttpExtra)
        }
    }

    @Test fun conflictingDownloadKeysAreNotSilentlyReplaced() {
        for (format in XrayJsonExport.Format.entries) {
            assertTrue(runCatching { XrayJsonExport.build(profile("publicKey", true), format) }.isFailure)
        }
    }

    @Test fun legacyCapabilityRejectsMainMldsaSetting() {
        val bean = profile("publicKey").apply {
            realityMldsa65Verify = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1952) { (it % 251).toByte() })
        }
        assertTrue(XrayJsonExport.supports(bean, XrayJsonExport.Format.MODERN))
        assertFalse(XrayJsonExport.supports(bean, XrayJsonExport.Format.LEGACY))
    }
}
