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

    @Test fun boundDeletionUsesFreshRowAndChecksDependenciesBeforeWrite() {
        val row = ProxyEntity(id = 7, groupId = 2, rx = 99, ping = 20)
        val calls = mutableListOf<String>()
        val removed = ProfileRemoval.removeBoundWithinTransaction(7L, 2L,
            { calls.add("read:$it"); row },
            { calls.add("guard"); assertSame(row, it.single()) },
            { calls.add("delete"); assertSame(row, it.single()); 1 })
        assertSame(row, removed.single())
        assertEquals(listOf("read:7", "guard", "delete"), calls)
    }

    @Test fun boundDeletionRejectsMissingMovedOrDifferentIdentity() {
        for (row in listOf(null, ProxyEntity(id = 7, groupId = 3), ProxyEntity(id = 8, groupId = 2))) {
            assertTrue(runCatching {
                ProfileRemoval.removeBoundWithinTransaction(7L, 2L, { row },
                    { error("unexpected dependency check") }, { error("unexpected delete") })
            }.exceptionOrNull() is ProfileEditConflict)
        }
    }

    @Test fun boundDeletionRejectsNewProfileBeforeAnyRead() {
        assertTrue(runCatching {
            ProfileRemoval.removeBoundWithinTransaction(0L, 2L,
                { error("unexpected read") }, { error("unexpected guard") }, { error("unexpected delete") })
        }.exceptionOrNull() is ProfileEditConflict)
    }

    @Test fun boundDeletionPreservesDependencyFailureAndSkipsWrite() {
        val failure = IllegalArgumentException("referenced profile")
        assertSame(failure, runCatching {
            ProfileRemoval.removeBoundWithinTransaction(7L, 2L,
                { ProxyEntity(id = 7, groupId = 2) }, { throw failure }, { error("unexpected delete") })
        }.exceptionOrNull())
    }

    @Test fun boundDeletionRequiresExactlyOneAffectedRowAndPropagatesWriteFailure() {
        val row = ProxyEntity(id = 7, groupId = 2)
        for (count in listOf(0, 2)) {
            assertTrue(runCatching {
                ProfileRemoval.removeBoundWithinTransaction(7L, 2L, { row }, {}, { count })
            }.exceptionOrNull() is ProfileEditConflict)
        }
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            ProfileRemoval.removeBoundWithinTransaction(7L, 2L, { row }, {}, { throw failure })
        }.exceptionOrNull())
    }

}
