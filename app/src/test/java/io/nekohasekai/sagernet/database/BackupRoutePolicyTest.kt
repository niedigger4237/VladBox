package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class BackupRoutePolicyTest {
    private fun leaf(id: Long, address: String) = ProxyEntity(id = id, groupId = 1).putBean(
        VMessBean().apply { name = "Fixture"; serverAddress = address; serverPort = 443; initializeDefaultValues() })
    private fun snapshot(id: String, outbound: Long) = RouteProfiles.Snapshot(
        id, id, listOf(RuleEntity(name = "Pinned", outbound = outbound)), "proxy", "remote")
    private fun plan(profiles: List<ProxyEntity>? = null, routing: RouteProfiles.Backup? = null,
                     legacy: List<RuleEntity>? = null) =
        BackupImportPlan(profiles, null, legacy, routing, null, null)

    @Test fun rejectsMissingOrReusedIdsInRetainedInactiveRoutes() {
        val old = leaf(7, "old.example")
        val routes = RouteProfiles.Backup("default", listOf(snapshot("default", 0), snapshot("inactive", 7)))
        BackupRoutePolicy.validateReferences(plan(listOf(old)), listOf(old), routes)
        assertTrue(runCatching {
            BackupRoutePolicy.validateReferences(plan(emptyList()), listOf(old), routes)
        }.isFailure)
        assertTrue(runCatching {
            BackupRoutePolicy.validateReferences(plan(listOf(leaf(7, "other.example"))), listOf(old), routes)
        }.isFailure)
    }

    @Test fun completeRestoreMayReplaceBothProfileAndMatchingRule() {
        val routes = RouteProfiles.Backup("default", listOf(snapshot("default", 7)))
        val replacement = RouteProfiles.Backup("default", listOf(snapshot("default", 9)))
        BackupRoutePolicy.validateReferences(plan(listOf(leaf(9, "new.example")), replacement),
            listOf(leaf(7, "old.example")), routes)
        assertTrue(runCatching {
            BackupRoutePolicy.validateReferences(plan(routing = replacement), listOf(leaf(7, "old.example")), routes)
        }.isFailure)
    }

    @Test fun settingsOnlyCannotOverwriteProfileOwnedModesOrDnsRules() {
        val old = listOf(KeyValuePair(Key.ROUTE_FINAL).put("direct"),
            KeyValuePair(Key.DNS_MAIN).put("remote"), KeyValuePair("activeDnsRulesV1").put("[]"))
        val rows = mutableMapOf(Key.ROUTE_FINAL to KeyValuePair(Key.ROUTE_FINAL).put("proxy"),
            Key.DNS_MAIN to KeyValuePair(Key.DNS_MAIN).put("direct"),
            "activeDnsRulesV1" to KeyValuePair("activeDnsRulesV1").put("changed"))
        BackupRoutePolicy.preserveUnselectedRouteSettings(rows, old, false, false)
        assertEquals("direct", rows[Key.ROUTE_FINAL]?.string)
        assertEquals("remote", rows[Key.DNS_MAIN]?.string)
        assertEquals("[]", rows["activeDnsRulesV1"]?.string)
    }

    @Test fun validatesSplitDnsMetadataWithoutChangingCustomJson() {
        val config = """{"_nf_dns_target":"dns-direct","action":"route"}"""
        val rule = RuleEntity(config = config, outbound = -1)
        BackupRoutePolicy.validateRule(rule)
        assertEquals(config, rule.config)
        assertTrue(runCatching {
            BackupRoutePolicy.validateRule(rule.copy(config = """{"_nf_dns_target":"unknown"}"""))
        }.isFailure)
    }
}
