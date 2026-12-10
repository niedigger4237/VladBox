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
