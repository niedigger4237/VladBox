package com.niefigger.hub.ui.compose

import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.service.traffic.DashboardTrafficSample
import org.junit.Assert.*
import org.junit.Test

class ConnectionStateReducerTest {
    private fun active() = ConnectionUiState(
        status = "status", mode = "mode", connected = true,
        tx = "10", rx = "20", txBytes = 10L, rxBytes = 20L,
        trafficHistory = listOf(DashboardTrafficSample(1000L, 20L, 10L)),
        trafficSessionId = 7L, chainVisibilityRevision = 3L,
        lastSpeedSampleMs = 1000L, serviceState = State.Connected,
    )

    @Test fun selectorHotSwitchRetainsHistoryAndAdvancesEventRevision() {
        val before = active()
        val result = ConnectionStateReducer.serviceState(before, State.Connected, 7L)
        assertEquals(before.copy(chainVisibilityRevision = 4L), result)
        assertSame(before.trafficHistory, result.trafficHistory)
    }

    @Test fun newSessionAndWaitingClearOnlySessionScopedSpeedAndHistory() {
        val before = active()
        val expected = before.copy(tx = "", rx = "", txBytes = 0L, rxBytes = 0L,
            trafficHistory = emptyList(), trafficSessionId = 8L,
            chainVisibilityRevision = 4L, lastSpeedSampleMs = 0L)
        assertEquals(expected, ConnectionStateReducer.serviceState(before, State.Connected, 8L))
        assertEquals(expected.copy(trafficSessionId = 0L, serviceState = State.Waiting),
            ConnectionStateReducer.serviceState(before, State.Waiting, 7L))
        assertEquals(expected.copy(trafficSessionId = 0L, serviceState = State.Stopped),
            ConnectionStateReducer.serviceState(before, State.Stopped, 7L))
    }

    @Test fun staleDuplicateAndUnqualifiedSamplesAreIgnored() {
        val before = active()
        for ((session, time) in listOf(8L to 2000L, 7L to 1000L, 7L to 999L, 7L to 0L, 0L to 2000L)) {
            assertSame(before, ConnectionStateReducer.speed(before, "new", "new", 3L, 4L, session, time, true))
        }
    }

    @Test fun validSpeedAndInvalidRateRetainOriginalHistorySemantics() {
        val before = active()
        val valid = ConnectionStateReducer.speed(before, "3", "4", 3L, 4L, 7L, 2000L, true)
        assertEquals(before.copy(tx = "3", rx = "4", txBytes = 3L, rxBytes = 4L,
            lastSpeedSampleMs = 2000L, trafficHistory = before.trafficHistory + DashboardTrafficSample(2000L, 4L, 3L)), valid)
        val invalid = ConnectionStateReducer.speed(valid, "bad", "bad", 99L, 99L, 7L, 3000L, false)
        assertEquals(valid.copy(tx = "", rx = "", txBytes = 0L, rxBytes = 0L, lastSpeedSampleMs = 3000L), invalid)
        assertSame(invalid, ConnectionStateReducer.speed(invalid, "old", "old", 1L, 1L, 7L, 2500L, true))
    }

    @Test fun resumeSnapshotDeduplicatesHistoryButDoesNotSuppressFormattedSpeed() {
        val before = active()
        val restored = ConnectionStateReducer.restoreHistory(before, 7L,
            longArrayOf(1000L, 99L, 99L, 2000L, 5L, 6L), 3000L)
        assertEquals(listOf(DashboardTrafficSample(1000L, 20L, 10L),
            DashboardTrafficSample(2000L, 5L, 6L)), restored.trafficHistory)
        assertEquals(1000L, restored.lastSpeedSampleMs)
        val speed = ConnectionStateReducer.speed(restored, "6", "5", 6L, 5L, 7L, 2000L, true)
        assertSame(restored.trafficHistory, speed.trafficHistory)
        assertEquals(2000L, speed.lastSpeedSampleMs)
        assertEquals("6", speed.tx)
        assertEquals("5", speed.rx)
        assertSame(before, ConnectionStateReducer.restoreHistory(before, 8L, longArrayOf(2000L, 1L, 2L), 3000L))
        val stopped = before.copy(serviceState = State.Stopped)
        assertSame(stopped, ConnectionStateReducer.restoreHistory(stopped, 7L, longArrayOf(2000L, 1L, 2L), 3000L))
    }

    @Test fun expiryIsStrictAndSessionQualifiedWithoutClearingHistory() {
        val before = active()
        assertSame(before, ConnectionStateReducer.expireSpeed(before, 8L, 1001L))
        assertSame(before, ConnectionStateReducer.expireSpeed(before, 7L, 1000L))
        assertEquals(before.copy(tx = "", rx = "", txBytes = 0L, rxBytes = 0L),
            ConnectionStateReducer.expireSpeed(before, 7L, 1001L))
    }

    @Test fun disconnectedStateOnlyAcceptsLocalStatsBarReset() {
        val before = active().copy(serviceState = State.Stopped, trafficSessionId = 0L)
        assertSame(before, ConnectionStateReducer.speed(before, "old", "old", 9L, 9L, 7L, 2000L, true))
        assertEquals(before.copy(tx = "", rx = "", txBytes = 0L, rxBytes = 0L),
            ConnectionStateReducer.speed(before, "", "", 9L, 9L, 0L, 0L, false))
    }
}
