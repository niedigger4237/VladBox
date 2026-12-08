package com.niefigger.hub.fmt

import com.google.gson.JsonObject
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.utils.JavaUtil.gson
import org.junit.Assert.*
import org.junit.Test

class ManagedBuiltInRoutesTest {
    private val entryTags = listOf("tun-in", "mixed-in")
    private fun route(vararg existing: Rule_DefaultOptions) = RouteOptions().apply {
        rules = existing.toMutableList()
    }
    private fun typed(route: RouteOptions) = route.rules.map { it as Rule_DefaultOptions }
    private fun merged(route: RouteOptions) = JsonObject().apply {
        add("route", JsonObject().apply {
            add("rules", gson.toJsonTree(route.rules.map { it.asMap() }))
        })
    }

    @Test fun bothHijacksAndResolvePreserveHeadUserAndTailOrder() {
        val mapping = Rule_DefaultOptions().apply { inbound = listOf("mapping"); outbound = TAG_DIRECT }
        val user = Rule_DefaultOptions().apply { domain = listOf("example.org"); outbound = TAG_PROXY }
        val route = route(mapping, user)
        val prefix = requireNotNull(appendManagedBuiltInRoutes(route, entryTags,
            DnsHijackPolicy.plan("both", false), { true }, { "prefer_ipv4" }, { true }))
        val rules = typed(route)
        assertEquals(8, rules.size)
        assertEquals("sniff", rules[0].action)
        assertEquals(entryTags, rules[0].inbound)
        assertEquals(listOf("dns"), rules[0].sniffer)
        assertEquals("hijack-dns", rules[1].action)
        assertEquals(listOf("dns"), rules[1].protocol)
        assertEquals("hijack-dns", rules[2].action)
        assertEquals(listOf(53), rules[2].port)
        assertEquals("resolve", rules[3].action)
        assertEquals(entryTags, rules[3].inbound)
        assertEquals("prefer_ipv4", rules[3].strategy)
        assertSame(mapping, rules[4])
        assertSame(user, rules[5])
        assertEquals(TAG_BYPASS, rules[6].outbound)
        assertEquals(true, rules[6].ip_is_private)
        assertEquals("reject", rules[7].action)
        assertEquals(listOf("224.0.0.0/3", "ff00::/8"), rules[7].ip_cidr)
        assertEquals(rules[7].ip_cidr, rules[7].source_ip_cidr)
        assertEquals(3, prefix.size())
        assertEquals(gson.toJsonTree(rules.take(3).map { it.asMap() }), prefix)
        assertTrue(DnsHijackPolicy.retainsGeneratedHead(merged(route), prefix))
        route.rules.add(0, user)
        assertFalse(DnsHijackPolicy.retainsGeneratedHead(merged(route), prefix))
    }

    @Test fun sniffAndHijackModesKeepTheirExactGeneratedActions() {
        for (general in listOf(false, true)) {
            for (mode in listOf("both", "protocol", "port", "off", "unknown")) {
                val route = route()
                val prefix = appendManagedBuiltInRoutes(route, entryTags,
                    DnsHijackPolicy.plan(mode, general), { false }, { error("Resolve disabled") }, { false })
                val protocol = mode == "both" || mode == "protocol"
                val port = mode == "both" || mode == "port"
                val expected = mutableListOf<String>()
                if (general || protocol) expected += "sniff"
                if (protocol) expected += "hijack-dns"
                if (port) expected += "hijack-dns"
                val rules = typed(route)
                assertEquals(expected + "reject", rules.map { it.action })
                if (general || protocol) {
                    assertEquals(entryTags, rules.first().inbound)
                    assertEquals(if (general) null else listOf("dns"), rules.first().sniffer)
                }
                if (protocol || port) {
                    assertEquals(expected.size, requireNotNull(prefix).size())
                    assertTrue(DnsHijackPolicy.retainsGeneratedHead(merged(route), prefix))
                } else {
                    assertNull(prefix)
                }
            }
        }
    }

    @Test fun resolveAndLanSettingsAreReadLazilyInExistingOrder() {
        val user = Rule_DefaultOptions().apply { outbound = TAG_PROXY }
        val route = route(user)
        val calls = mutableListOf<String>()
        val prefix = appendManagedBuiltInRoutes(route, entryTags, DnsHijackPolicy.plan("off", false),
            { calls += "resolve"; assertSame(user, route.rules.single()); true },
            { calls += "strategy"; assertSame(user, route.rules.single()); "ipv4_only" },
            { calls += "lan"; assertEquals("resolve", typed(route).first().action); false })
        assertNull(prefix)
        assertEquals(listOf("resolve", "strategy", "lan"), calls)
        val rules = typed(route)
        assertEquals("ipv4_only", rules[0].strategy)
        assertSame(user, rules[1])
        assertEquals("reject", rules[2].action)
        assertEquals(3, rules.size)
    }
}
