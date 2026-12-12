package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectBean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayAutoSelectDefinitionTest {
    internal fun fixture(): JSONObject {
        val outbounds = JSONArray()
        for (i in 1..14) {
            val tag = if (i == 1) "proxy" else "proxy-$i"
            val stream = JSONObject("""{"network":"tcp","security":"reality","realitySettings":{"serverName":"example.net","fingerprint":"firefox","password":"AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA","shortId":"abcd"}}""")
            if (i == 10) stream.getJSONObject("realitySettings").put("fingerprint", "qq")
            if (i % 2 == 0 && i <= 10) {
                stream.put("network", "grpc")
                stream.put("grpcSettings", JSONObject().put("serviceName", "fixture")
                    .put("authority", if (i == 10) "" else "example.net").put("mode", false))
            }
            outbounds.put(JSONObject().put("tag", tag).put("protocol", "vless")
                .put("settings", JSONObject().put("address", "node$i.example.org").put("port", 443)
                    .put("id", "00000000-0000-4000-8000-000000000001").put("encryption", "none"))
                .put("streamSettings", stream))
        }
        outbounds.put(JSONObject("""{"tag":"direct","protocol":"freedom"}"""))
        outbounds.put(JSONObject("""{"tag":"block","protocol":"blackhole"}"""))
        return JSONObject("""{
            "remarks":"🇪🇺 АВТО | Самый быстрый ⚡️",
            "dns":{"servers":["https://example.org/dns-query"]},
            "inbounds":[{"tag":"provider-inbound"}],
            "routing":{"balancers":[{"tag":"Super_Balancer","strategy":{"type":"leastLoad","settings":{"maxRTT":"3s","expected":1,"baselines":["3s"],"tolerance":1}},"fallbackTag":"direct"}],
                "rules":[{"outboundTag":"direct"},{"network":"tcp,udp","balancerTag":"Super_Balancer"}]},
            "burstObservatory":{"subjectSelector":["proxy"],"pingConfig":{"timeout":"3s","interval":"8h","sampling":1,"destination":"https://connectivitycheck.gstatic.com/generate_204","connectivity":""}}
        }""").apply {
            put("outbounds", outbounds)
            val selectors = JSONArray().put("proxy")
            for (i in 2..17) selectors.put("proxy-$i")
            getJSONObject("routing").getJSONArray("balancers").getJSONObject(0).put("selector", selectors)
        }
    }

    @Test fun happTopologyPreservesRealMembersAndMonitoringWithoutProviderRoutes() {
        val source = fixture()
        val bean = XrayAutoSelectDefinition.prepare(source).single()
        val d = JSONObject(bean.definition)
        assertEquals(source.getString("remarks"), bean.name)
        assertEquals(14, d.getJSONArray("members").length())
        assertEquals(14, d.getJSONArray("observedTags").length())
        assertEquals("leastLoad", d.getJSONObject("strategy").getString("type"))
        assertEquals("3s", d.getJSONObject("strategy").getJSONObject("settings").getString("maxRTT"))
        assertEquals("BURST", d.getString("monitorKind"))
        assertEquals("8h", d.getJSONObject("monitorSettings").getJSONObject("pingConfig").getString("interval"))
        assertEquals("direct", d.getString("sourceFallbackTag"))
        assertEquals("fail-closed", d.getString("fallbackPolicy"))
        assertFalse(d.has("routing"))
        assertFalse(d.has("dns"))
        assertFalse(d.has("inbounds"))
        assertFalse(d.getJSONObject("monitorSettings").has("subjectSelector"))
        assertEquals("grpc", d.getJSONArray("members").getJSONObject(1).getJSONObject("streamSettings").getString("network"))
        val copy = bean.clone()
        assertNotSame(bean, copy)
        assertEquals(bean.name, copy.name)
        assertEquals(bean.definition, copy.definition)
        val restored = KryoConverters.deserializeBackup(AutoSelectBean(), KryoConverters.serialize(bean))
        assertEquals(bean.name, restored.name)
        assertEquals(bean.definition, restored.definition)
    }

    @Test fun noExplicitGroupMeansNoAutoSelect() {
        assertTrue(XrayAutoSelectDefinition.prepare(JSONObject("""{"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"address":"127.0.0.1","port":443}}]}""")).isEmpty())
    }

    @Test fun incompleteMonitorAndHelperMembershipAreRejected() {
        val partial = fixture()
        partial.getJSONObject("burstObservatory").put("subjectSelector", JSONArray().put("proxy-2"))
        assertTrue(runCatching { XrayAutoSelectDefinition.prepare(partial) }.isFailure)
        val helper = fixture()
        helper.getJSONObject("routing").getJSONArray("balancers").getJSONObject(0)
            .put("selector", JSONArray().put("proxy").put("direct"))
        helper.getJSONObject("burstObservatory").put("subjectSelector", JSONArray().put("proxy").put("direct"))
        assertTrue(runCatching { XrayAutoSelectDefinition.prepare(helper) }.isFailure)
    }
}
