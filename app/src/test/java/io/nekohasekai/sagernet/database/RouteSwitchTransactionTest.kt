package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class RouteSwitchTransactionTest {
    private data class State(val id: String, val routes: List<String>, val dns: String)
    private val old = State("default", listOf("ads", "ru"), "remote")
    private val next = State("other", listOf("direct"), "direct_only")

    @Test fun appliesActiveInputsBeforePublishingSelection() {
        var active = old
        var published = old
        RouteSwitchTransaction.apply(old, next, { active = it }, {
            assertEquals(next, active)
            published = it
        })
        assertEquals(next, active)
        assertEquals(next, published)
    }

    @Test fun failuresRestoreBothStoresEvenAfterPartialWrites() {
        for (phase in listOf("active", "publish")) {
            var active = old
            var published = old
            val failure = IllegalStateException(phase)
            val result = runCatching {
                RouteSwitchTransaction.apply(old, next, {
                    active = it
                    if (it == next && phase == "active") throw failure
                }, {
                    published = it
                    if (it == next && phase == "publish") throw failure
                })
            }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(old, active)
            assertEquals(old, published)
        }
    }

    @Test fun rollbackFailureDoesNotHideOriginalOrSkipOtherCompensation() {
        val initial = IllegalStateException("publish")
        val rollback = IllegalStateException("active rollback")
        var published = old
        val error = runCatching {
            RouteSwitchTransaction.apply(old, next, {
                if (it == old) throw rollback
            }, {
                published = it
                if (it == next) throw initial
            })
        }.exceptionOrNull()
        assertSame(initial, error)
        assertEquals(listOf(rollback), error!!.suppressed.toList())
        assertEquals(old, published)
    }

    private class SimulatedDeath : Error()

    @Test fun processDeathAtEveryWriteBoundaryRollsBackOnNextAccess() {
        for (phase in listOf("prepared", "room", "preferences", "snapshot")) {
            val directory = kotlin.io.path.createTempDirectory("route-switch").toFile()
            try {
                val file = java.io.File(directory, "pending")
                val journal = RouteSwitchJournal(file) {}
                var routes = old.routes
                var dns = old.dns
                var selected = old.id
                fun writeActive(value: State) { routes = value.routes; dns = value.dns }
                val result = runCatching {
                    RouteSwitchTransaction.applyJournaled(old, next, {
                        journal.prepare(it.id)
                        if (phase == "prepared") throw SimulatedDeath()
                    }, {
                        routes = it.routes
                        if (phase == "room") throw SimulatedDeath()
                        dns = it.dns
                        if (phase == "preferences") throw SimulatedDeath()
                    }, {
                        selected = it.id
                        if (phase == "snapshot") throw SimulatedDeath()
                    }, journal::clear)
                }
                assertTrue(result.exceptionOrNull() is SimulatedDeath)
                val reopened = RouteSwitchJournal(file) {}
                assertEquals(old.id, reopened.read())
                RouteSwitchTransaction.recover(old, ::writeActive, { selected = it.id }, reopened::clear)
                assertEquals(old.routes, routes)
                assertEquals(old.dns, dns)
                assertEquals(old.id, selected)
                assertNull(reopened.read())
            } finally { directory.deleteRecursively() }
        }
    }

    @Test fun failedRecoveryRetainsJournalAndSuccessfulCommitRemovesIt() {
        val directory = kotlin.io.path.createTempDirectory("route-recovery").toFile()
        try {
            val journal = RouteSwitchJournal(java.io.File(directory, "pending")) {}
            var active = old
            var published = old
            val failure = runCatching {
                RouteSwitchTransaction.applyJournaled(old, next, { journal.prepare(it.id) }, {
                    active = it
                    if (it == old) error("rollback failed")
                }, { error("publish failed") }, journal::clear)
            }.exceptionOrNull()
            assertNotNull(failure)
            assertEquals(old.id, journal.read())
            RouteSwitchTransaction.recover(old, { active = it }, { published = it }, journal::clear)
            assertNull(journal.read())
            RouteSwitchTransaction.applyJournaled(old, next, { journal.prepare(it.id) },
                { active = it }, { published = it }, journal::clear)
            assertEquals(next, active)
            assertEquals(next, published)
            assertNull(journal.read())
        } finally { directory.deleteRecursively() }
    }

    @Test fun unpublishedTemporaryRecordIsIgnoredButCorruptPublishedRecordFailsClosed() {
        val directory = kotlin.io.path.createTempDirectory("route-journal").toFile()
        try {
            val file = java.io.File(directory, "pending")
            java.io.File(directory, "pending.tmp").writeText("partial")
            val journal = RouteSwitchJournal(file) {}
            assertNull(journal.read())
            assertFalse(java.io.File(directory, "pending.tmp").exists())
            file.writeText("corrupt")
            assertTrue(runCatching { journal.read() }.isFailure)
            assertTrue(file.exists())
        } finally { directory.deleteRecursively() }
    }

}
