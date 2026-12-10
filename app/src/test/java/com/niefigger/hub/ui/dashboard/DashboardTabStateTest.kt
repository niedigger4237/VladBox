package com.niefigger.hub.ui.dashboard

import org.junit.Assert.*
import org.junit.Test

class DashboardTabStateTest {
    @Test fun searchAndFilterAreIndependentAcrossTabs() {
        val tabs = DashboardTabState()
        tabs.toggleSearch()
        assertEquals(1, tabs.tab)
        tabs.connections.changeQuery("example")
        tabs.changeRouteFilter("Proxy")
        val connectionList = tabs.connections.listState
        tabs.tab = 3
        tabs.toggleSearch()
        tabs.rules.changeQuery("Domain")
        tabs.tab = 1
        assertTrue(tabs.connections.open)
        assertEquals("example", tabs.connections.query)
        assertEquals("Proxy", tabs.routeFilter)
        assertSame(connectionList, tabs.connections.listState)
        tabs.toggleSearch()
        assertEquals("", tabs.connections.query)
        assertFalse(tabs.connections.open)
        assertEquals("Domain", tabs.rules.query)
        assertNotSame(connectionList, tabs.connections.listState)
    }

    @Test fun newCoreSessionResetsOnlySessionDependentNavigation() {
        val tabs = DashboardTabState()
        tabs.setSession(1L)
        tabs.selectedGroup = "proxy"
        val proxy = tabs.proxyList("proxy")
        val rules = tabs.rules.listState
        tabs.setSession(1L)
        assertSame(proxy, tabs.proxyList("proxy"))
        assertSame(rules, tabs.rules.listState)
        tabs.setSession(2L)
        assertNull(tabs.selectedGroup)
        assertNotSame(proxy, tabs.proxyList("proxy"))
        assertNotSame(rules, tabs.rules.listState)
    }

    @Test fun proxyScrollCacheIsBoundedAndKeepsRecentGroups() {
        val tabs = DashboardTabState()
        val first = tabs.proxyList("first")
        val recent = tabs.proxyList("recent")
        for (i in 0..13) tabs.proxyList("group$i")
        assertSame(recent, tabs.proxyList("recent"))
        tabs.proxyList("new")
        assertSame(recent, tabs.proxyList("recent"))
        assertNotSame(first, tabs.proxyList("first"))
    }
}
