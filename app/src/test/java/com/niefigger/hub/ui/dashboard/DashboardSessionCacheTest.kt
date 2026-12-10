package com.niefigger.hub.ui.dashboard

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DashboardSessionCacheTest {
    @Test fun rulesAndTypesExpireIndependentlyButMetadataSurvives() {
        val cache = DashboardSessionCache()
        cache.setSession(1L)
        val rules = listOf(DashboardRule("Domain", "example.org", "proxy", 1))
        val profiles = JSONObject().put("managedSelector", true)
        cache.putRules(1L, 1000L, rules)
        cache.putTypes(1L, 2000L, mapOf("proxy" to "Selector"))
        cache.putProfiles(1L, profiles)
        cache.setSession(1L)
        assertEquals(rules, cache.rules(1L, 30999L)?.value)
        assertEquals(31000L, cache.rules(1L, 30999L)?.expiresAt)
        assertNull(cache.rules(1L, 31000L))
        assertEquals("Selector", cache.types(1L, 31999L)?.value?.get("proxy"))
        assertNull(cache.types(1L, 32000L))
        assertSame(profiles, cache.profiles(1L))
    }

    @Test fun newSessionRejectsLateWritesAndOldInvalidations() {
        val cache = DashboardSessionCache()
        cache.setSession(1L)
        cache.putRules(1L, 1000L, emptyList())
        cache.putProfiles(1L, JSONObject())
        cache.setSession(2L)
        assertNull(cache.rules(1L, 1000L))
        assertNull(cache.rules(2L, 1000L))
        assertNull(cache.profiles(2L))
        cache.putProfiles(1L, JSONObject())
        assertNull(cache.profiles(2L))
        cache.putTypes(2L, 2000L, mapOf("a" to "Direct"))
        cache.invalidateTypes(1L)
        assertEquals("Direct", cache.types(2L, 2000L)?.value?.get("a"))
        cache.setSession(0L)
        cache.putTypes(0L, 2000L, emptyMap())
        assertNull(cache.types(0L, 2000L))
        assertNull(cache.types(2L, 2000L))
    }

    @Test fun emptyRulesAreValidAndFailuresInvalidateOnlyAffectedEntry() {
        val cache = DashboardSessionCache()
        cache.setSession(3L)
        cache.putRules(3L, 1000L, emptyList())
        cache.putProfiles(3L, JSONObject())
        assertEquals(emptyList<DashboardRule>(), cache.rules(3L, 1001L)?.value)
        cache.invalidateRules(3L)
        assertNull(cache.rules(3L, 1001L))
        assertNotNull(cache.profiles(3L))
        cache.invalidateProfiles(3L)
        assertNull(cache.profiles(3L))
    }
}
