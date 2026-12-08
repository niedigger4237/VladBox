package com.niefigger.hub.database

import org.junit.Assert.*
import org.junit.Test

class ProfileRemovalTest {
    @Test fun duplicateIdsAreReadOnceAndSelectionClearsAfterCommit() {
        val rows = listOf(ProxyEntity(id = 7, groupId = 2), ProxyEntity(id = 8, groupId = 3))
        val calls = mutableListOf<String>()
        var selected = 8L
        val removed = ProfileRemoval.removeWithinFence(listOf(7L, 8L, 7L),
            readProfiles = { calls.add("read"); assertEquals(listOf(7L, 8L), it); rows },
            checkDependencies = { calls.add("guard"); assertSame(rows, it) },
            deleteTransaction = { calls.add("commit"); assertSame(rows, it); assertEquals(8L, selected) },
            selectedProxy = { calls.add("selected"); selected },
            clearSelectedProxy = { calls.add("clear"); selected = 0L })
        assertSame(rows, removed)
        assertEquals(listOf("read", "guard", "commit", "selected", "selected", "clear"), calls)
        assertEquals(0L, selected)
    }

    @Test fun absentRowsSkipTransactionAndSelection() {
        val rows = emptyList<ProxyEntity>()
        val removed = ProfileRemoval.removeWithinFence(listOf(7L),
            { rows }, { assertSame(rows, it) },
            { error("Unexpected transaction") }, { error("Unexpected selection read") },
            { error("Unexpected selection clear") })
        assertSame(rows, removed)
    }

    @Test fun dependencyFailureStopsBeforeWriteOrSelection() {
        val failure = IllegalArgumentException("referenced profile")
        val actual = runCatching {
            ProfileRemoval.removeWithinFence(listOf(7L),
                { listOf(ProxyEntity(id = 7)) }, { throw failure },
                { error("Unexpected transaction") }, { error("Unexpected selection read") },
                { error("Unexpected selection clear") })
        }.exceptionOrNull()
        assertSame(failure, actual)
    }

    @Test fun countMismatchAbortsBeforeSelectionCleanup() {
        val rows = listOf(ProxyEntity(id = 7), ProxyEntity(id = 8))
        val failure = runCatching {
            ProfileRemoval.removeWithinFence(listOf(7L, 8L),
                { rows }, {}, { ProfileRemoval.requireDeletedCount(it, 1) },
                { error("Unexpected selection read") }, { error("Unexpected selection clear") })
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("Proxy profiles changed during deletion", failure?.message)
        ProfileRemoval.requireDeletedCount(rows, 2)
    }

    @Test fun unrelatedSelectionSurvivesRemoval() {
        val rows = listOf(ProxyEntity(id = 7))
        val removed = ProfileRemoval.removeWithinFence(listOf(7L),
            { rows }, {}, { ProfileRemoval.requireDeletedCount(it, 1) },
            { 9L }, { error("Unrelated selection must survive") })
        assertSame(rows, removed)
    }
}
