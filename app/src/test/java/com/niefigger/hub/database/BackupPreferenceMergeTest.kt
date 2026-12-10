package com.niefigger.hub.database

import com.niefigger.hub.Key
import com.niefigger.hub.database.preference.KeyValuePair
import org.junit.Assert.*
import org.junit.Test

class BackupPreferenceMergeTest {
    private fun selection(profile: Long, group: Long) = listOf(
        KeyValuePair(Key.PROFILE_ID).put(profile),
        KeyValuePair(Key.PROFILE_GROUP).put(group),
        KeyValuePair(Key.PROFILE_CURRENT).put(profile))
    private fun plan(profiles: List<ProxyEntity>? = null, groups: List<ProxyGroup>? = null,
                     settings: List<KeyValuePair>? = null, routing: RouteProfiles.Backup? = null,
                     dns: String? = null) =
        BackupImportPlan(profiles, groups, null, routing, dns, settings)
    private fun prepare(plan: BackupImportPlan, old: List<KeyValuePair>,
                        profiles: List<ProxyEntity> = emptyList(), groups: List<ProxyGroup> = emptyList()) =
        BackupPreferenceMerge.prepare(plan, old, plan.profiles != null && plan.groups != null,
            { profiles }, { groups }).associateBy { it.key }

    @Test fun profilesOnlyClearsReusedSelectionWithoutReadingCurrentRows() {
        val plan = plan(listOf(ProxyEntity(id = 7, groupId = 3)), listOf(ProxyGroup(id = 3)))
        val rows = BackupPreferenceMerge.prepare(plan, selection(7, 3), true,
            { error("Unexpected profile lookup") }, { error("Unexpected group lookup") }).associateBy { it.key }
        assertEquals(0L, rows[Key.PROFILE_ID]?.long)
        assertEquals(3L, rows[Key.PROFILE_GROUP]?.long)
        assertEquals(0L, rows[Key.PROFILE_CURRENT]?.long)
    }

    @Test fun settingsOnlyPreservesLocalSelectionAndConsent() {
        val old = selection(7, 3) + listOf(KeyValuePair("startOnBoot").put(false),
            KeyValuePair(Key.DNS_CACHE_GENERATION).put("previous-vpn"),
            KeyValuePair(Key.ROOT_DNS_CACHE_GENERATION).put("previous-root"),
            KeyValuePair(Key.ROUTE_FINAL).put("direct"),
            KeyValuePair(Key.DNS_MAIN).put("remote"),
            KeyValuePair("activeDnsRulesV1").put("[]"))
        val incoming = selection(9, 4) + listOf(KeyValuePair("startOnBoot").put(true),
            KeyValuePair(Key.SERVICE_MODE).put(Key.MODE_ROOT_BPF2SOCKS),
            KeyValuePair(Key.ROUTE_FINAL).put("proxy"),
            KeyValuePair(Key.DNS_MAIN).put("direct"),
            KeyValuePair("activeDnsRulesV1").put("changed"))
        val rows = prepare(plan(settings = incoming), old,
            listOf(ProxyEntity(id = 7), ProxyEntity(id = 9)),
            listOf(ProxyGroup(id = 3), ProxyGroup(id = 4)))
        assertEquals(7L, rows[Key.PROFILE_ID]?.long)
        assertEquals(3L, rows[Key.PROFILE_GROUP]?.long)
        assertEquals(0L, rows[Key.PROFILE_CURRENT]?.long)
        assertEquals(false, rows["startOnBoot"]?.boolean)
        assertEquals(Key.MODE_ROOT_BPF2SOCKS, rows[Key.SERVICE_MODE]?.string)
        assertEquals("direct", rows[Key.ROUTE_FINAL]?.string)
        assertEquals("remote", rows[Key.DNS_MAIN]?.string)
        assertEquals("[]", rows["activeDnsRulesV1"]?.string)
        assertNotNull(rows[Key.DNS_CACHE_GENERATION]?.string)
        assertNotNull(rows[Key.ROOT_DNS_CACHE_GENERATION]?.string)
        assertNotEquals("previous-vpn", rows[Key.DNS_CACHE_GENERATION]?.string)
        assertNotEquals("previous-root", rows[Key.ROOT_DNS_CACHE_GENERATION]?.string)
        assertEquals(7L, old.first { it.key == Key.PROFILE_CURRENT }.long)
        assertEquals(9L, incoming.first { it.key == Key.PROFILE_ID }.long)
    }

    @Test fun jointRestoreAcceptsValidImportedIdsAndRejectsMissingIds() {
        val profiles = listOf(ProxyEntity(id = 9, groupId = 4))
        val groups = listOf(ProxyGroup(id = 4))
        val valid = prepare(plan(profiles, groups, selection(9, 4)), selection(7, 3))
        assertEquals(9L, valid[Key.PROFILE_ID]?.long)
        assertEquals(4L, valid[Key.PROFILE_GROUP]?.long)
        val missing = prepare(plan(profiles, groups, selection(7, 3)), selection(7, 3))
        assertEquals(0L, missing[Key.PROFILE_ID]?.long)
        assertEquals(4L, missing[Key.PROFILE_GROUP]?.long)
        val empty = prepare(plan(emptyList(), emptyList(), selection(9, 4)), selection(7, 3))
        assertEquals(0L, empty[Key.PROFILE_ID]?.long)
        assertEquals(-1L, empty[Key.PROFILE_GROUP]?.long)
    }

    @Test fun settingsOnlyFallsBackWhenLocalIdsNoLongerExist() {
        val rows = prepare(plan(settings = selection(9, 4)), selection(7, 3),
            listOf(ProxyEntity(id = 9)), listOf(ProxyGroup(id = 4)))
        assertEquals(0L, rows[Key.PROFILE_ID]?.long)
        assertEquals(4L, rows[Key.PROFILE_GROUP]?.long)
    }

    @Test fun routingOnlyUsesActiveSnapshotAndDoesNotReadProfileRows() {
        val old = selection(7, 3) + KeyValuePair(Key.ROUTE_FINAL).put("old")
        val route = RouteProfiles.Backup("active", listOf(
            RouteProfiles.Snapshot("default", "Default", emptyList(), "direct", "direct"),
            RouteProfiles.Snapshot("active", "Active", emptyList(), "proxy", "remote", null)))
        val rows = BackupPreferenceMerge.prepare(plan(routing = route), old, false,
            { error("Unexpected profile lookup") }, { error("Unexpected group lookup") }).associateBy { it.key }
        assertEquals(7L, rows[Key.PROFILE_ID]?.long)
        assertEquals(3L, rows[Key.PROFILE_GROUP]?.long)
        assertEquals("proxy", rows[Key.ROUTE_FINAL]?.string)
        assertEquals("remote", rows[Key.DNS_MAIN]?.string)
        assertEquals("[]", rows["activeDnsRulesV1"]?.string)
        assertEquals(0L, rows[Key.PROFILE_CURRENT]?.long)
    }

    @Test fun legacyDnsOnlyPreservesOtherRouteSettings() {
        val old = selection(7, 3) + listOf(KeyValuePair(Key.ROUTE_FINAL).put("direct"),
            KeyValuePair(Key.DNS_MAIN).put("remote"))
        val rows = BackupPreferenceMerge.prepare(plan(dns = "[{}]"), old, false,
            { error("Unexpected profile lookup") }, { error("Unexpected group lookup") }).associateBy { it.key }
        assertEquals("direct", rows[Key.ROUTE_FINAL]?.string)
        assertEquals("remote", rows[Key.DNS_MAIN]?.string)
        assertEquals("[{}]", rows["activeDnsRulesV1"]?.string)
        assertEquals(7L, rows[Key.PROFILE_ID]?.long)
    }
}
