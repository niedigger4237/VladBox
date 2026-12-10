package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRemovalValidationTest {
    private fun leaf(id: Long) = ProxyEntity(id = id).putBean(VMessBean().apply {
        name = "Server $id"
        serverAddress = "example.org"
        serverPort = 443
        initializeDefaultValues()
    })

    @Test fun emptyRemovalDoesNotReadSnapshots() {
        SubscriptionRemovalValidation.requireSafe(emptyList(),
            { error("Unexpected route read") },
            { error("Unexpected profile read") },
            { error("Unexpected group read") })
    }

    @Test fun snapshotsReadOnceInOriginalOrderForUnreferencedRemoval() {
        val reads = mutableListOf<String>()
        val removed = leaf(10)
        SubscriptionRemovalValidation.requireSafe(listOf(removed),
            { reads.add("routes"); listOf("Inactive" to RuleEntity(outbound = 11)) },
            { reads.add("profiles"); listOf(removed, leaf(11)) },
            { reads.add("groups"); listOf(ProxyGroup(frontProxy = 11)) })
        assertEquals(listOf("routes", "profiles", "groups"), reads)
    }

    @Test fun chainBothGroupHopsAndInactiveRulesBlockRemoval() {
        val removed = leaf(10)
        val chain = ProxyEntity(id = 20).putBean(ChainBean().apply {
            name = "Chain 20"; proxies = listOf(10L, 11L); initializeDefaultValues()
        })
        val group = ProxyGroup(name = "Fixture", frontProxy = 10, landingProxy = 10)
        val failure = runCatching {
            SubscriptionRemovalValidation.requireSafe(listOf(removed),
                { listOf("Inactive" to RuleEntity(name = "Pinned", outbound = 10, enabled = false)) },
                { listOf(removed, chain) },
                { listOf(group) })
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("Subscription update would remove referenced profiles. Change these dependencies first: " +
            "Server 10 -> Proxy Chain: Chain 20; Server 10 -> Front Proxy: Fixture; " +
            "Server 10 -> Landing Proxy: Fixture; Server 10 -> Inactive / Pinned", failure?.message)
    }

    @Test fun longConflictReportRetainsFirstEightAndRemainingCount() {
        val removed = leaf(10)
        val groups = (1..10).map { ProxyGroup(id = it.toLong(), name = "G$it", frontProxy = 10) }
        val failure = runCatching {
            SubscriptionRemovalValidation.requireSafe(listOf(removed), { emptyList() },
                { listOf(removed) }, { groups })
        }.exceptionOrNull()
        assertEquals("Subscription update would remove referenced profiles. Change these dependencies first: " +
            (1..8).joinToString("; ") { "Server 10 -> Front Proxy: G$it" } +
            " (+2 more)", failure?.message)
    }

    @Test fun routeSnapshotFailureStopsBeforeDaoReads() {
        val expected = IllegalStateException("fixture")
        val actual = runCatching {
            SubscriptionRemovalValidation.requireSafe(listOf(leaf(10)),
                { throw expected }, { error("Unexpected profile read") }, { error("Unexpected group read") })
        }.exceptionOrNull()
        assertSame(expected, actual)
    }
}
