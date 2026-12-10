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

    @Test fun realManagedSelectorPrecedesSyntheticOverview() {
        assertTrue(DashboardProxyPolicy.priority("proxy", false, true) <
            DashboardProxyPolicy.priority("GLOBAL", true, true))
        assertTrue(DashboardProxyPolicy.priority("other", false, false) <
            DashboardProxyPolicy.priority("GLOBAL", true, false))
        assertEquals(1, DashboardProxyPolicy.priority("proxy", false, false))
    }
}
