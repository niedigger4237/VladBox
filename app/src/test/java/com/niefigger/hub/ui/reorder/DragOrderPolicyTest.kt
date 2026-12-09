package com.niefigger.hub.ui.reorder

import org.junit.Assert.*
import org.junit.Test

class DragOrderPolicyTest {
    private data class Row(val id: Long, var order: Long)

    private class Fixture {
        val rows = mutableListOf(Row(1, 10), Row(2, 20), Row(3, 50), Row(4, 90))
        val pending = linkedMapOf<Long, Row>()

        fun move(from: Int, to: Int) = DragOrderPolicy.move(from, to,
            itemAt = { rows[it] },
            placeAt = { index, row -> rows[index] = row },
            readOrder = { it.order },
            writeOrder = { row, order -> row.order = order },
            markUpdated = { pending[it.id] = it })

        fun ids() = rows.map { it.id }
        fun orders() = rows.map { it.order }
    }

    @Test fun forwardMoveRotatesExistingNonContiguousOrderSlots() {
        val f = Fixture()
        f.move(0, 2)
        assertEquals(listOf(2L, 3L, 1L, 4L), f.ids())
        assertEquals(listOf(10L, 20L, 50L, 90L), f.orders())
        assertEquals(listOf(2L, 3L, 1L), f.pending.keys.toList())
    }

    @Test fun backwardMovePreservesExistingOrderSlots() {
        val f = Fixture()
        f.move(3, 1)
        assertEquals(listOf(1L, 4L, 2L, 3L), f.ids())
        assertEquals(listOf(10L, 20L, 50L, 90L), f.orders())
        assertEquals(listOf(3L, 2L, 4L), f.pending.keys.toList())
    }

    @Test fun repeatedMovesKeepOneLatestEntryPerStableIdDespiteMutableHash() {
        val f = Fixture()
        f.move(0, 2)
        f.move(2, 0)
        assertEquals(listOf(1L, 2L, 3L, 4L), f.ids())
        assertEquals(listOf(10L, 20L, 50L, 90L), f.orders())
        assertEquals(listOf(2L, 3L, 1L), f.pending.keys.toList())
        assertEquals(3, f.pending.size)
        assertEquals(listOf(20L, 50L, 10L), f.pending.values.map { it.order })
    }

    @Test fun sameIndexRetainsLegacySingleRowMark() {
        val f = Fixture()
        f.move(1, 1)
        assertEquals(listOf(1L, 2L, 3L, 4L), f.ids())
        assertEquals(listOf(2L), f.pending.keys.toList())
        assertSame(f.rows[1], f.pending[2L])
    }

    @Test fun filteredListRotatesOnlyVisibleSlots() {
        val f = Fixture()
        val hidden = f.rows.removeAt(1)
        f.move(2, 0)
        assertEquals(listOf(4L, 1L, 3L), f.ids())
        assertEquals(listOf(10L, 50L, 90L), f.orders())
        assertEquals(20L, hidden.order)
        assertFalse(f.pending.containsKey(hidden.id))
    }
}
