package com.niefigger.hub.subscription.parse

import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionJsonParserTest {
    // Synthetic DER-shaped data; cryptographic parsing is exercised by NF Core.
    private fun masqueNode(h2: Boolean = false, auto: Boolean = false) = JSONObject()
        .put("type", "masque").put("tag", "WARP MASQUE").put("system", false)
        .put("address", "192.0.2.1").put("port", 443).put("use_http2", h2)
        .put("credentials", JSONObject().put("private_key", "MAMCAQE=")
            .put("public_key", "MAMCAQI=").put("ipv4", "192.0.2.2/32")
            .put("ipv6", "2001:db8::2/128"))
        .put("tls", JSONObject().put("insecure", false)).apply {
            if (auto) put("auto_http2", true).put("http2_address", "192.0.2.3").put("http2_port", 8443)
        }

    @Test fun masqueFragmentsUseExistingCustomOutboundSchema() {
        for (node in listOf(masqueNode(), masqueNode(h2 = true), masqueNode(auto = true))) {
            for (input in listOf(node, JSONObject().put("outbounds", JSONArray().put(node)), JSONArray().put(node))) {
                val bean = SubscriptionJsonParser.parseJSON(input).single() as ConfigBean
                assertEquals(1, bean.type)
                assertEquals("WARP MASQUE", bean.name)
                assertEquals("MASQUE (NF Core)", bean.displayType())
                assertEquals(node.toString(), JSONObject(bean.config).toString())
                assertEquals(bean.config, bean.clone().config)
            }
        }
    }

    @Test fun rejectMasqueEnrollmentAndUnsafeOptions() {
        val invalid = listOf(
            masqueNode().apply { remove("credentials") },
            masqueNode().put("profile", JSONObject()),
            masqueNode().put("system", true),
            masqueNode().put("tls", JSONObject().put("insecure", true)),
            masqueNode().put("port", "443"),
            masqueNode(auto = true).put("use_http2", true),
            masqueNode(auto = true).apply { remove("http2_address") },
            masqueNode().apply { getJSONObject("credentials").put("private_key", "SECRET-INVALID") }
        )
        for (node in invalid) {
            val failure = runCatching { SubscriptionJsonParser.parseJSON(node) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertFalse(failure!!.message.orEmpty().contains("SECRET-INVALID"))
        }
    }

    @Test fun managedOutboundsAndEndpointsRetainOrderAndEndpointName() {
        val json = JSONObject("""{
            "outbounds":[{"type":"direct","tag":"direct"},
                {"type":"socks","tag":"proxy","server":"example.org","server_port":1080,"remarks":"SOCKS"}],
            "endpoints":[{"type":"wireguard","tag":"WG","name":"wg0","peers":[]}],
            "route":{"final":"proxy"}
        }""")
        val result = RawUpdater.parseJSON(json, "fixture.json").map { it as ConfigBean }
        assertEquals(listOf("SOCKS", "WG"), result.map { it.name })
        assertTrue(result.all { it.type == 1 })
        val outbound = JSONObject(result[0].config)
        assertFalse(outbound.has("remarks"))
        assertEquals("example.org", outbound.getString("server"))
        assertEquals("wg0", JSONObject(result[1].config).getString("name"))
        assertTrue(json.getJSONArray("outbounds").getJSONObject(1).has("remarks"))
        assertEquals(result.map { it.config },
            SubscriptionJsonParser.parseJSON(json, "fixture.json").map { (it as ConfigBean).config })
    }

    @Test fun arrayRecursionPreservesSingleFileNameAndSkipsScalars() {
        val node = JSONObject("""{"type":"socks","tag":"proxy","server":"example.org","server_port":1080}""")
        val single = JSONArray().put(JSONArray().put(node))
        assertEquals("fixture", RawUpdater.parseJSON(single, "fixture.json").single().name)
        val multiple = JSONArray().put(node).put(123).put(JSONArray().put(node))
        val names = RawUpdater.parseJSON(multiple, "fixture.json").map { it.name }
        assertEquals(listOf("example.org:1080", "example.org:1080"), names)
        assertTrue(RawUpdater.parseJSON(JSONArray().put(false).put(JSONObject())).isEmpty())
    }

    @Test fun xrayDispatchAndLegacyTrojanGoRemainTyped() {
        val xray = JSONObject("""{"protocol":"vless","settings":{
            "address":"example.org","port":443,"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}}""")
        val vless = RawUpdater.parseJSON(xray).single() as VMessBean
        assertTrue(vless.isVLESS)
        assertEquals("example.org", vless.serverAddress)
        xray.getJSONObject("settings").put("password", "invalid-cross-protocol-field")
        assertTrue(runCatching { RawUpdater.parseJSON(xray) }.isFailure)
        val legacy = RawUpdater.parseJSON(JSONObject("""{"remote_addr":"example.org","password":"fixture","remarks":"TG"}"""))
            .single() as TrojanGoBean
        assertEquals("fixture", legacy.password)
        assertEquals("TG", legacy.name)
    }
}
