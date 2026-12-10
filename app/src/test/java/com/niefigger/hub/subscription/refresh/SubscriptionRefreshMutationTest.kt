package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRefreshMutationTest {
    private fun bean(name: String, host: String = "example.org") = VMessBean().apply {
        this.name = name
        serverAddress = host
        serverPort = 443
        uuid = "00000000-0000-4000-8000-000000000001"
        alterId = -1
        initializeDefaultValues()
    }

    private fun row(id: Long, order: Long, name: String) =
        ProxyEntity(id = id, groupId = 7, userOrder = order, tx = 123, rx = 456).putBean(bean(name))

    private fun chain(order: Long) =
        ProxyEntity(id = 30, groupId = 7, userOrder = order).putBean(ChainBean().apply {
            name = "Local chain"
            proxies = listOf(10L, 10L)
            initializeDefaultValues()
        })

    @Test fun mixedMutationKeepsWriteOrderStableIdentityAndReport() {
        val existing = row(10, 2, "Old").apply {
            uuid = "stable"
            status = 1
            ping = 123
            error = "previous"
            requireBean().customOutboundJson = """{"tag":"local"}"""
        }
        val removed = row(20, 1, "Removed")
        val local = chain(1)
        val plan = SubscriptionRefreshPolicy.Plan(listOf(
            SubscriptionRefreshPolicy.Entry(bean("New", "new.example.org"), existing),
            SubscriptionRefreshPolicy.Entry(bean("Added"), null)
        ), listOf(removed))
        val report = SubscriptionRefreshMutation()
        val calls = mutableListOf<String>()
        report.apply(ProxyGroup(id = 7), plan, listOf(local),
            addProxy = {
                calls.add("add")
                assertEquals(7L, it.groupId)
                assertEquals(2L, it.userOrder)
                assertEquals("Added", it.displayName())
                40L
            },
            updateProxy = {
                calls.add("update")
                assertEquals(listOf(10L, 30L), it.map { row -> row.id })
                assertSame(existing, it[0])
                assertSame(local, it[1])
                assertEquals(listOf(1L, 3L), it.map { row -> row.userOrder })
            },
            deleteProxy = { calls.add("delete"); assertSame(removed, it.single()) },
            countByGroup = { calls.add("count"); assertEquals(7L, it); 3L })
        assertEquals(listOf("add", "update", "delete", "count"), calls)
        assertEquals(listOf(10L, 40L, 20L), report.changedIds)
        assertEquals(setOf(20L), report.deletedIds)
        assertEquals(listOf("Added"), report.added)
        assertEquals(mapOf("Old" to "New"), report.updated)
        assertEquals(listOf("Removed"), report.deleted)
        assertEquals(3, report.changed)
        assertTrue(report.reordered)
        assertEquals(10L, existing.id)
        assertEquals("stable", existing.uuid)
        assertEquals(123L, existing.tx)
        assertEquals(456L, existing.rx)
        assertEquals(0, existing.status)
        assertEquals(0, existing.ping)
        assertNull(existing.error)
        assertEquals("""{"tag":"local"}""", existing.requireBean().customOutboundJson)
        assertEquals(listOf(10L, 10L), local.chainBean!!.proxies)
    }

    @Test fun reorderOnlyDoesNotReportConnectionChange() {
        val existing = row(10, 2, "Same")
        val local = chain(1)
        val report = SubscriptionRefreshMutation()
        val plan = SubscriptionRefreshPolicy.Plan(
            listOf(SubscriptionRefreshPolicy.Entry(bean("Same"), existing)), emptyList())
        report.apply(ProxyGroup(id = 7), plan, listOf(local),
            addProxy = { error("Unexpected add") },
            updateProxy = { assertEquals(listOf(10L, 30L), it.map { row -> row.id }) },
            deleteProxy = { error("Unexpected delete") },
            countByGroup = { 2L })
        assertTrue(report.reordered)
        assertEquals(0, report.changed)
        assertTrue(report.changedIds.isEmpty())
        assertTrue(report.updated.isEmpty())
        assertEquals(1L, existing.userOrder)
        assertEquals(2L, local.userOrder)
    }

    @Test fun noOpRefreshOnlyChecksRowCount() {
        val existing = row(10, 1, "Same")
        val report = SubscriptionRefreshMutation()
        var reads = 0
        report.apply(ProxyGroup(id = 7), SubscriptionRefreshPolicy.Plan(
            listOf(SubscriptionRefreshPolicy.Entry(bean("Same"), existing)), emptyList()), emptyList(),
            addProxy = { error("Unexpected add") },
            updateProxy = { error("Unexpected update") },
            deleteProxy = { error("Unexpected delete") },
            countByGroup = { reads++; 1L })
        assertEquals(1, reads)
        assertEquals(0, report.changed)
        assertFalse(report.reordered)
    }

    @Test fun rowCountMismatchAndWriteFailurePropagateToTransactionOwner() {
        val report = SubscriptionRefreshMutation()
        val empty = SubscriptionRefreshPolicy.Plan(emptyList(), emptyList())
        val mismatch = runCatching {
            report.apply(ProxyGroup(id = 7), empty, emptyList(),
                { error("Unexpected add") }, { error("Unexpected update") },
                { error("Unexpected delete") }, { 1L })
        }.exceptionOrNull()
        assertTrue(mismatch is IllegalStateException)
        assertEquals("Subscription profile count mismatch", mismatch?.message)
        val failure = IllegalStateException("write failed")
        val actual = runCatching {
            SubscriptionRefreshMutation().apply(ProxyGroup(id = 7),
                SubscriptionRefreshPolicy.Plan(listOf(SubscriptionRefreshPolicy.Entry(bean("New"), null)), emptyList()),
                emptyList(), { throw failure }, { error("Unexpected update") },
                { error("Unexpected delete") }, { error("Unexpected count") })
        }.exceptionOrNull()
        assertSame(failure, actual)
    }

    @Test fun matchedRenameAndUnreferencedRemovalPreserveLocalChain() {
        val existing = row(10, 1, "Old").apply {
            uuid = "stable"
            status = 1
            ping = 123
            requireBean().customConfigJson = """{"local":true}"""
        }
        val removed = row(20, 2, "Removed").apply {
            requireBean().serverAddress = "removed.example.org"
        }
        val local = chain(3)
        val all = listOf(existing, removed, local)
        val group = ProxyGroup(id = 7)
        val plan = SubscriptionRefreshPolicy.match(
            all.filter { it.chainBean == null }, listOf(bean("Renamed")))
        assertSame(existing, plan.entries.single().previous)
        assertSame(removed, plan.removed.single())

        SubscriptionRemovalValidation.requireSafe(plan.removed,
            { emptyList() }, { all }, { listOf(group) })

        val report = SubscriptionRefreshMutation()
        val calls = mutableListOf<String>()
        report.apply(group, plan, all.filter { it.chainBean != null },
            addProxy = { error("Rename must not insert") },
            updateProxy = {
                calls.add("update")
                assertEquals(listOf(10L, 30L), it.map { row -> row.id })
                assertSame(existing, it[0])
                assertSame(local, it[1])
            },
            deleteProxy = { calls.add("delete"); assertSame(removed, it.single()) },
            countByGroup = { calls.add("count"); 2L })
        assertEquals(listOf("update", "delete", "count"), calls)
        assertEquals(mapOf("Old" to "Renamed"), report.updated)
        assertEquals(listOf(10L, 20L), report.changedIds)
        assertEquals(setOf(20L), report.deletedIds)
        assertEquals(2, report.changed)
        assertTrue(report.reordered)
        assertEquals("stable", existing.uuid)
        assertEquals(123L, existing.tx)
        assertEquals(456L, existing.rx)
        assertEquals(1, existing.status)
        assertEquals(123, existing.ping)
        assertEquals("""{"local":true}""", existing.requireBean().customConfigJson)
        assertEquals(listOf(10L, 10L), local.chainBean!!.proxies)
        assertEquals(2L, local.userOrder)
    }

    @Test fun matchedPlanCannotRemoveReferencedChainMember() {
        val existing = row(10, 1, "Referenced")
        val retained = row(20, 2, "Retained").apply {
            requireBean().serverAddress = "retained.example.org"
        }
        val local = chain(3)
        val all = listOf(existing, retained, local)
        val group = ProxyGroup(id = 7)
        val plan = SubscriptionRefreshPolicy.match(
            all.filter { it.chainBean == null }, listOf(bean("Retained", "retained.example.org")))
        assertSame(retained, plan.entries.single().previous)
        assertSame(existing, plan.removed.single())
        val report = SubscriptionRefreshMutation()
        val failure = runCatching {
            SubscriptionRemovalValidation.requireSafe(plan.removed,
                { emptyList() }, { all }, { listOf(group) })
            report.apply(group, plan, listOf(local),
                { error("Unexpected insert") }, { error("Unexpected update") },
                { error("Unexpected delete") }, { error("Unexpected count") })
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("Referenced -> Proxy Chain: Local chain"))
        assertEquals(0, report.changed)
        assertTrue(report.changedIds.isEmpty())
        assertEquals(2L, retained.userOrder)
        assertEquals(3L, local.userOrder)
    }
}
