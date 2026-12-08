package com.niefigger.hub.database

import org.junit.Assert.*
import org.junit.Test

class GroupRemovalTest {
    @Test fun removedIdsPreserveOrderAndClearSelectedProfile() {
        val profiles = listOf(ProxyEntity(id = 8), ProxyEntity(id = 7), ProxyEntity(id = 8))
        var reads = 0
        var clears = 0
        val ids = GroupRemoval.removedIds(profiles, { reads++; 7L }, { clears++ })
        assertEquals(listOf(8L, 7L, 8L), ids)
        assertEquals(1, reads)
        assertEquals(1, clears)
    }

    @Test fun unrelatedSelectionIsRetained() {
        val ids = GroupRemoval.removedIds(listOf(ProxyEntity(id = 7)), { 8L },
            { error("Unrelated selected profile must survive") })
        assertEquals(listOf(7L), ids)
    }

    @Test fun emptyRemovalStillReadsSelectionOnceWithoutClearing() {
        var reads = 0
        val ids = GroupRemoval.removedIds(emptyList(), { reads++; 7L },
            { error("Empty removal must not clear selection") })
        assertTrue(ids.isEmpty())
        assertEquals(1, reads)
    }

    @Test fun selectionFailureIsPropagated() {
        val failure = IllegalStateException("selection read failed")
        val actual = runCatching {
            GroupRemoval.removedIds(listOf(ProxyEntity(id = 7)), { throw failure },
                { error("Unexpected selection clear") })
        }.exceptionOrNull()
        assertSame(failure, actual)
    }
}
