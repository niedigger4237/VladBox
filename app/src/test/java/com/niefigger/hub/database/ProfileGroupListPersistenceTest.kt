package com.niefigger.hub.database

import org.junit.Assert.*
import org.junit.Test

class ProfileGroupListPersistenceTest {
    @Test fun profileDragWritesOriginalRowsInIterationOrderThenClearsPendingMap() {
        val first = ProxyEntity(id = 7L, groupId = 2L, userOrder = 4L)
        val second = ProxyEntity(id = 3L, groupId = 2L, userOrder = 1L)
        val pending = linkedMapOf(first.id to first, second.id to second)
        val written = mutableListOf<ProxyEntity>()
        ProfileGroupListPersistence.savePendingOrder(pending) {
            assertEquals(2, pending.size)
            written.add(it)
        }
        assertSame(first, written[0])
        assertSame(second, written[1])
        assertEquals(listOf(4L, 1L), written.map { it.userOrder })
        assertTrue(pending.isEmpty())
    }

    @Test fun groupDragWritesExistingRowsWithoutReassigningOrderOrIds() {
        val first = ProxyGroup(id = 9L, userOrder = 8L)
        val second = ProxyGroup(id = 4L, userOrder = 2L)
        val pending = linkedMapOf(first.id to first, second.id to second)
        val written = mutableListOf<ProxyGroup>()
        ProfileGroupListPersistence.savePendingOrder(pending) { written.add(it) }
        assertEquals(listOf(9L, 4L), written.map { it.id })
        assertEquals(listOf(8L, 2L), written.map { it.userOrder })
        assertTrue(pending.isEmpty())
    }

    @Test fun failedOrderWriteKeepsPendingMapAndStopsFurtherWrites() {
        val pending = linkedMapOf(7L to 7L, 3L to 3L, 9L to 9L)
        val calls = mutableListOf<Long>()
        val failure = IllegalStateException("fixture")
        val result = runCatching {
            ProfileGroupListPersistence.savePendingOrder(pending) {
                calls.add(it)
                if (it == 3L) throw failure
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(listOf(7L, 3L), calls)
        assertEquals(listOf(7L, 3L, 9L), pending.values.toList())
    }

    @Test fun profileUndoPreservesOriginalIdsGroupOrderAndInputSequence() {
        val first = ProxyEntity(id = 7L, groupId = 2L, userOrder = 5L)
        val second = ProxyEntity(id = 3L, groupId = 2L, userOrder = 2L)
        val rows = mutableListOf<ProxyEntity>()
        ProfileGroupListPersistence.restoreProfileRows(listOf(4 to first, 1 to second)) { rows.add(it) }
        assertSame(first, rows[0])
        assertSame(second, rows[1])
        assertEquals(listOf(7L, 3L), rows.map { it.id })
        assertEquals(listOf(5L, 2L), rows.map { it.userOrder })
        assertEquals(listOf(2L, 2L), rows.map { it.groupId })
    }

    @Test fun failedUndoInsertPropagatesAndStopsLaterInserts() {
        val rows = listOf(ProxyEntity(id = 1L), ProxyEntity(id = 2L), ProxyEntity(id = 3L))
        val calls = mutableListOf<Long>()
        val failure = IllegalStateException("fixture")
        val result = runCatching {
            ProfileGroupListPersistence.restoreProfileRows(rows.mapIndexed { index, row -> index to row }) {
                calls.add(it.id)
                if (it.id == 2L) throw failure
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(listOf(1L, 2L), calls)
    }

    @Test fun profileOrderWritesOnlyIdentityGroupAndOrder() {
        val first = ProxyEntity(id = 7L, groupId = 2L, userOrder = 4L, rx = 999L, tx = 888L, ping = 77)
        val second = ProxyEntity(id = 3L, groupId = 2L, userOrder = 1L)
        val pending = linkedMapOf(first.id to first, second.id to second)
        val calls = mutableListOf<Triple<Long, Long, Long>>()
        ProfileGroupListPersistence.writeProfileOrder(pending) { id, groupId, order ->
            calls.add(Triple(id, groupId, order))
        }
        assertEquals(listOf(Triple(7L, 2L, 4L), Triple(3L, 2L, 1L)), calls)
        assertTrue(pending.isEmpty())
        assertEquals(999L, first.rx)
        assertEquals(888L, first.tx)
        assertEquals(77, first.ping)
    }

    @Test fun groupOrderWritesOnlyIdentityAndOrder() {
        val row = ProxyGroup(id = 9L, userOrder = 8L, name = "fixture", isSelector = true)
        val pending = linkedMapOf(row.id to row)
        val calls = mutableListOf<Pair<Long, Long>>()
        ProfileGroupListPersistence.writeGroupOrder(pending) { id, order -> calls.add(id to order) }
        assertEquals(listOf(9L to 8L), calls)
        assertTrue(pending.isEmpty())
        assertTrue(row.isSelector)
        assertEquals("fixture", row.name)
    }

    @Test fun emptyOrderAndUndoHaveNoWrites() {
        ProfileGroupListPersistence.savePendingOrder(mutableMapOf<Long, ProxyGroup>()) { error("unexpected write") }
        ProfileGroupListPersistence.restoreProfileRows(emptyList()) { error("unexpected insert") }
    }
}
