package com.niefigger.hub.ui

import com.niefigger.hub.bg.core.SessionDiagnosticItem
import com.niefigger.hub.bg.core.SessionDiagnosticSnapshot
import org.junit.Assert.*
import org.junit.Test

class SessionDiagnosticObservationTest {
    private val sample = SessionDiagnosticSnapshot("sampled",
        listOf(SessionDiagnosticItem("wireguard", "sampled", established = 1)))

    @Test fun currentSampleKeepsOnlyItsOwnCheckTime() {
        val observed = SessionDiagnosticObservation(101L, 12_345L, sample)
        val result = observed.forSession(101L)
        assertFalse(result.stale)
        assertEquals(sample, result.snapshot)
        assertEquals(12_345L, result.checkedAtMillis ?: -1L)
    }

    @Test fun stoppedOrReplacedSessionNeverPresentsOldHealthyData() {
        val observed = SessionDiagnosticObservation(101L, 12_345L, sample)
        for (id in listOf(0L, 102L)) {
            val result = observed.forSession(id)
            assertTrue(result.stale)
            assertNull(result.snapshot)
            assertNull(result.checkedAtMillis)
        }
    }

    @Test fun disconnectedSnapshotExpiresWhenAServiceStarts() {
        val unavailable = SessionDiagnosticSnapshot("unavailable")
        val observed = SessionDiagnosticObservation(0L, 12_345L, unavailable)
        assertEquals(unavailable, observed.forSession(0L).snapshot)
        assertTrue(observed.forSession(102L).stale)
        assertNull(observed.forSession(102L).snapshot)
    }

    @Test fun unverifiedReadNeverClaimsAHealthySample() {
        val unavailable = SessionDiagnosticSnapshot("unavailable")
        val observed = SessionDiagnosticObservation(null, 12_345L, unavailable)
        val result = observed.forSession(102L)
        assertFalse(result.stale)
        assertEquals(unavailable, result.snapshot)
        for (id in listOf<Long?>(null, 0L)) {
            val unsafe = SessionDiagnosticObservation(id, 12_345L, sample).forSession(id ?: 0L)
            assertTrue(unsafe.stale)
            assertNull(unsafe.snapshot)
        }
    }
}
