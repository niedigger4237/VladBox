package com.niefigger.hub.ui.dashboard

import org.junit.Assert.*
import org.junit.Test

class DashboardProxyPolicyTest {
    @Test fun snapshotPreservesGroupOrderAndSharedNodeMetadata() = kotlinx.coroutines.runBlocking {
        val response = org.json.JSONObject("""{"proxies":{
            "GLOBAL":{"type":"Fallback","all":["a","b","a"],"now":"a"},
            "proxy":{"type":"Selector","all":["a","b"],"now":"b"},
            "a":{"type":"WireGuard","countryCode":"ch","history":[{"delay":42}]},
            "b":{"type":"VLESS","history":[]}
        }}""")
        val metadata = org.json.JSONObject("""{"managedSelector":true,"profiles":{"a":{"name":"AWG CH","protocol":"AmneziaWG"}}}""")
        val first = DashboardProxyPolicy.snapshot(response, metadata, emptyMap())
        assertEquals(listOf("proxy", "GLOBAL"), first.groups.map { it.name })
        assertEquals(listOf("a", "b"), first.groups[1].nodes.map { it.name })
        val node = first.groups[0].nodes.first()
        assertEquals("AWG CH", node.displayName)
        assertEquals("AmneziaWG", node.protocol)
        assertEquals("CH", node.countryCode)
        assertEquals(42, node.delay)
        assertSame(node, first.groups[1].nodes.first())
        assertEquals("b", first.groups[0].selected)

        val tested = DashboardProxyPolicy.applyTestResults(first, setOf("a", "b"), mapOf("a" to 12))
        assertEquals(12, tested.groups[0].nodes[0].delay)
        assertTrue(tested.groups[1].nodes[1].failed)
        val refreshed = DashboardProxyPolicy.snapshot(response, metadata, tested.outcomes)
        assertEquals(12, refreshed.groups[0].nodes[0].delay)
        assertTrue(refreshed.groups[0].nodes[1].failed)
        response.getJSONObject("proxies").getJSONObject("a")
            .put("history", org.json.JSONArray("""[{"delay":99}]"""))
        val changed = DashboardProxyPolicy.snapshot(response, metadata, refreshed.outcomes)
        assertEquals(99, changed.groups[0].nodes[0].delay)
        assertFalse(changed.outcomes.containsKey("a"))
        assertTrue(changed.outcomes.containsKey("b"))
    }

    @Test fun autoSelectObservationAndManualResultsAreIndependent() = kotlinx.coroutines.runBlocking {
        val response = org.json.JSONObject("""{"proxies":{
            "proxy":{"type":"Selector","now":"auto","all":["auto","other"]},
            "auto":{"type":"AutoSelect","now":"","all":["a","b"],"auto_select":{
                "strategy":"leastLoad","observer":"burstObservatory","state":"running","tcp_pool":["a"],"udp_pool":[],
                "members":[{"tag":"first","outbound":"a","networks":["tcp"],"state":"available","samples":3,"failures":1,"delay_ms":21,"deviation_ms":4},
                {"tag":"second","outbound":"b","networks":["tcp","udp"],"state":"expired","samples":0,"failures":0}]}},
            "a":{"type":"VLESS","history":[]},
            "b":{"type":"VLESS","history":[]},
            "other":{"type":"Shadowsocks","history":[]}
        }}""")
        val first = DashboardProxyPolicy.snapshot(response, org.json.JSONObject(), emptyMap())
        val group = first.groups.first { it.isAutoSelect }
        assertEquals("", group.selected)
        assertEquals("leastLoad", group.autoStrategy)
        assertEquals(21L, group.autoSelect!!.members[0].delayMs)
        assertNull(group.nodes[0].delay)
        assertEquals(listOf("a","b"), DashboardProxyPolicy.manualTargets(group, first.groups))
        assertEquals(listOf("other"), DashboardProxyPolicy.manualTargets(first.groups.first { it.name == "proxy" }, first.groups))
        val tested = DashboardProxyPolicy.applyTestResults(first, setOf("a","b"), mapOf("a" to 123))
        val updated = tested.groups.first { it.isAutoSelect }
        assertEquals(123, updated.nodes[0].delay)
        assertTrue(updated.nodes[1].failed)
        assertEquals(group.autoSelect, updated.autoSelect)
        val next = DashboardProxyPolicy.snapshot(response, org.json.JSONObject(), tested.outcomes)
        assertEquals(21L, next.groups.first { it.isAutoSelect }.autoSelect!!.members[0].delayMs)
        assertEquals(123, next.groups.first { it.isAutoSelect }.nodes[0].delay)
        response.getJSONObject("proxies").getJSONObject("auto").put("now", "a")
        val invalid = DashboardProxyPolicy.snapshot(response, org.json.JSONObject(), tested.outcomes).groups.first { it.isAutoSelect }
        assertEquals("", invalid.selected)
        assertNull(invalid.autoSelect)
    }

    @Test fun realManagedSelectorPrecedesSyntheticOverview() {
        assertTrue(DashboardProxyPolicy.priority("proxy", false, true) <
            DashboardProxyPolicy.priority("GLOBAL", true, true))
        assertTrue(DashboardProxyPolicy.priority("other", false, false) <
            DashboardProxyPolicy.priority("GLOBAL", true, false))
        assertEquals(1, DashboardProxyPolicy.priority("proxy", false, false))
    }
}
