package com.niefigger.hub.database

import org.junit.Assert.*
import org.junit.Test

class ProfileGroupListPersistenceTest {
    @Test fun profileDragWritesImmutableEditsInInputOrder() {
        val edits = listOf(ProfileGroupListPersistence.ProfileOrderEdit(7L, 2L, 4L),
            ProfileGroupListPersistence.ProfileOrderEdit(3L, 2L, 1L))
        val calls = mutableListOf<Triple<Long, Long, Long>>()
        ProfileGroupListPersistence.writeProfileOrder(edits) { id, group, order ->
            calls.add(Triple(id, group, order))
        }
        assertEquals(listOf(Triple(7L, 2L, 4L), Triple(3L, 2L, 1L)), calls)
    }

    @Test fun groupDragWritesOriginalIdsAndOrders() {
        val edits = listOf(ProfileGroupListPersistence.GroupOrderEdit(9L, 8L),
            ProfileGroupListPersistence.GroupOrderEdit(4L, 2L))
        val calls = mutableListOf<Pair<Long, Long>>()
        ProfileGroupListPersistence.writeGroupOrder(edits) { id, order -> calls.add(id to order) }
        assertEquals(listOf(9L to 8L, 4L to 2L), calls)
    }

    @Test fun failedOrderWriteStopsFurtherWritesAndPropagates() {
        val edits = listOf(7L, 3L, 9L).map { ProfileGroupListPersistence.GroupOrderEdit(it, it) }
        val calls = mutableListOf<Long>()
        val failure = IllegalStateException("fixture")
        val result = runCatching {
            ProfileGroupListPersistence.writeGroupOrder(edits) { id, _ ->
                calls.add(id)
                if (id == 3L) throw failure
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(listOf(7L, 3L), calls)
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
        val edits = listOf(first, second).map { ProfileGroupListPersistence.ProfileOrderEdit(it.id, it.groupId, it.userOrder) }
        first.userOrder = 99L
        val calls = mutableListOf<Triple<Long, Long, Long>>()
        ProfileGroupListPersistence.writeProfileOrder(edits) { id, groupId, order ->
            calls.add(Triple(id, groupId, order))
        }
        assertEquals(listOf(Triple(7L, 2L, 4L), Triple(3L, 2L, 1L)), calls)
        assertEquals(99L, first.userOrder)
        assertEquals(999L, first.rx)
        assertEquals(888L, first.tx)
        assertEquals(77, first.ping)
    }

    @Test fun groupOrderWritesOnlyIdentityAndOrder() {
        val row = ProxyGroup(id = 9L, userOrder = 8L, name = "fixture", isSelector = true)
        val edits = listOf(ProfileGroupListPersistence.GroupOrderEdit(row.id, row.userOrder))
        row.userOrder = 22L
        val calls = mutableListOf<Pair<Long, Long>>()
        ProfileGroupListPersistence.writeGroupOrder(edits) { id, order -> calls.add(id to order) }
        assertEquals(listOf(9L to 8L), calls)
        assertEquals(22L, row.userOrder)
        assertTrue(row.isSelector)
        assertEquals("fixture", row.name)
    }

    @Test fun emptyOrderAndUndoHaveNoWrites() {
        ProfileGroupListPersistence.writeProfileOrder(emptyList()) { _, _, _ -> error("unexpected write") }
        ProfileGroupListPersistence.writeGroupOrder(emptyList()) { _, _ -> error("unexpected write") }
        ProfileGroupListPersistence.restoreProfileRows(emptyList()) { error("unexpected insert") }
    }
}
