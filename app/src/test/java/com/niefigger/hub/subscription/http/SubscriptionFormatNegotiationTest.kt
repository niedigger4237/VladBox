package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.util.encoding.Base64Codec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionFormatNegotiationTest {
    private val outbound = """{"tag":"proxy","protocol":"vless","settings":{"address":"one.example.org","port":443,"id":"00000000-0000-4000-8000-000000000001"}}"""
    private val config = """{"outbounds":[$outbound]}"""
    private val group = """{"remarks":"Auto fixture","outbounds":[$outbound,{"tag":"direct","protocol":"freedom"}],"routing":{"balancers":[{"tag":"auto","selector":["proxy"],"strategy":{"type":"leastPing"},"fallbackTag":"direct"}],"rules":[{"network":"tcp,udp","balancerTag":"auto"}]},"observatory":{"subjectSelector":["proxy"],"probeURL":"https://example.org/204"}}"""

    @Test fun explicitSuffixWithoutHostGuessingOrUrlMutation() {
        for (url in listOf("https://example.org/sub/token/v2ray-json",
            "https://other.example.org/token/v2ray-json/?a=1")) {
            assertEquals(SubscriptionFormatNegotiation.Expectation.XRAY_JSON,
                SubscriptionFormatNegotiation.expectation(url))
        }
        for (url in listOf("https://example.org/token", "https://example.org/token/json",
            "https://example.org/token?format=v2ray-json", "https://example.org/token/v2ray-json-other",
            "https://example.org/token/%76%32ray-json", "http://example.org/token/v2ray-json",
            "https://user@example.org/token/v2ray-json", "content://file/v2ray-json")) {
            assertEquals(SubscriptionFormatNegotiation.Expectation.AUTO,
                SubscriptionFormatNegotiation.expectation(url))
        }
    }

    @Test fun explicitPreferenceWorksWithoutFormatSpecificPath() {
        for (url in listOf("https://example.org/sub/token/json", "https://example.org/sub/token", "content://file/1")) {
            assertEquals(SubscriptionFormatNegotiation.Expectation.XRAY_JSON,
                SubscriptionFormatNegotiation.expectation(url, SubscriptionBean.FORMAT_XRAY_JSON))
        }
        assertTrue(runCatching { SubscriptionFormatNegotiation.expectation("https://example.org/sub", 99) }.isFailure)
    }

    @Test fun preferencePersistsWithoutChangingLegacyAutoEncoding() {
        val legacy = SubscriptionBean().apply { initializeDefaultValues(); link = "https://example.org/sub/json" }
        val before = KryoConverters.serialize(legacy)
        assertEquals(SubscriptionBean.FORMAT_AUTO, KryoConverters.subscriptionDeserialize(before).responseFormat.toInt())
        assertArrayEquals(before, KryoConverters.serialize(KryoConverters.subscriptionDeserialize(before)))
        legacy.responseFormat = SubscriptionBean.FORMAT_XRAY_JSON
        val bytes = KryoConverters.serialize(legacy)
        val restored = KryoConverters.deserializeBackup(SubscriptionBean(), bytes)
        assertEquals(SubscriptionBean.FORMAT_XRAY_JSON, restored.responseFormat.toInt())
        assertEquals(legacy.link, restored.link)
        assertFalse(restored.sendDeviceId)
        assertArrayEquals(bytes, KryoConverters.serialize(restored))
        assertEquals(SubscriptionBean.FORMAT_XRAY_JSON, KryoConverters.subscriptionDeserialize(bytes).responseFormat.toInt())
        legacy.responseFormat = 99
        assertTrue(runCatching { KryoConverters.serialize(legacy) }.isFailure)
    }

    @Test fun acceptsPlainWrappedStandardAndUrlSafeJson() {
        for (body in listOf(config, "\uFEFF$config", Base64Codec.encode(config.toByteArray()),
            Base64Codec.encodeUrlWithoutPadding(config.toByteArray()),
            Base64Codec.encode(config.toByteArray()).chunked(40).joinToString("\n"))) {
            assertEquals(config, SubscriptionFormatNegotiation.xrayDocument(body))
        }
    }

    @Test fun flatLinksAndLoopbackAreNotJson() {
        val links = (1..27).joinToString("\n") { i ->
            val host = if (i <= 2) "127.0.0.1" else "node$i.example.org"
            val port = if (i == 2) 8443 else 443
            "vless://00000000-0000-4000-8000-000000000001@$host:$port#Auto"
        }
        assertNull(SubscriptionFormatNegotiation.xrayDocument(links))
        assertNull(SubscriptionFormatNegotiation.xrayDocument(Base64Codec.encode(links.toByteArray())))
    }

    @Test fun mixedXrayDocumentsKeepGroupAndOrdinaryProfile() = runBlocking {
        val body = "[$group,$config]"
        val parsed = requireNotNull(SubscriptionFormatNegotiation.xrayDocument(body))
        val beans = requireNotNull(SubscriptionFormatParser.parseRaw(parsed, allowAutoSelectDefinitions = true))
        assertEquals(2, beans.size)
        assertEquals(1, beans.count { it is AutoSelectBean })
        assertEquals(1, JSONObject((beans.first() as AutoSelectBean).definition).getJSONArray("members").length())
    }

    @Test fun rejectsNonXrayAndMalformedDocumentsWithoutFallback() {
        assertNull(SubscriptionFormatNegotiation.xrayDocument("""{"outbounds":[{"type":"socks","server":"example.org","server_port":1080}]}"""))
        assertNull(SubscriptionFormatNegotiation.xrayDocument("""[$config,{"unrelated":true}]"""))
        assertNull(SubscriptionFormatNegotiation.xrayDocument("[]"))
        for (body in listOf(config + " {}", """{"outbounds":[],"outbounds":[]}""", "{",
            "[".repeat(30) + "]".repeat(30))) {
            assertTrue(runCatching { SubscriptionFormatNegotiation.xrayDocument(body) }.isFailure)
        }
    }
}
