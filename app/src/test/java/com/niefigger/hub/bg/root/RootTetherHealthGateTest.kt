package com.niefigger.hub.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootTetherHealthGateTest {
    @Test fun oldDownstreamWorkCannotSurvivePauseAndResume() {
        val gate = RootTetherHealthGate(RootHealth.RUNNING)
        val old = checkNotNull(gate.runningEpoch())
        assertTrue(gate.permits(old))
        assertTrue(gate.update(RootHealth.INACTIVE))
        assertNull(gate.runningEpoch())
        assertFalse(gate.permits(old))
        assertTrue(gate.update(RootHealth.RUNNING))
        assertFalse(gate.permits(old))
        assertTrue(gate.permits(checkNotNull(gate.runningEpoch())))
    }

    @Test fun uncertainAndTerminalStatesDoNotPermitTetherChanges() {
        val gate = RootTetherHealthGate(RootHealth.RUNNING)
        for (state in listOf(RootHealth.UNKNOWN, RootHealth.TRANSITIONING,
            RootHealth.FAILED, RootHealth.ABSENT)) {
            gate.update(state)
            assertNull(gate.runningEpoch())
        }
    }

    @Test fun failedServiceControlCycleInvalidatesPendingDownstreamWork() {
        val gate = RootTetherHealthGate(RootHealth.RUNNING)
        val old = checkNotNull(gate.runningEpoch())
        assertTrue(gate.update(RootHealth.CYCLE_FAILED))
        assertNull(gate.runningEpoch())
        assertFalse(gate.permits(old))
        assertTrue(gate.update(RootHealth.RUNNING))
        assertFalse(gate.permits(old))
        assertTrue(gate.permits(checkNotNull(gate.runningEpoch())))
    }

    @Test fun duplicateRunningDoesNotInvalidateWork() {
        val gate = RootTetherHealthGate(RootHealth.RUNNING)
        val epoch = checkNotNull(gate.runningEpoch())
        assertFalse(gate.update(RootHealth.RUNNING))
        assertTrue(gate.permits(epoch))
    }

    @Test fun everyNonRunningObservationInvalidatesDownstreamConfirmationAcrossResume() {
        for (interruption in RootHealth.values().filter { it != RootHealth.RUNNING }) {
            val gate = RootTetherHealthGate(RootHealth.RUNNING)
            val downstream = RootDownstreamConfirmation<String>(1200L)
            val changed: (String, String) -> Boolean = { previous, next -> previous != next }
            var now = 0L
            val old = checkNotNull(gate.runningEpoch())
            downstream.enterEpoch(old)
            assertEquals(1200L, downstream.remaining("hotspot", changed) { now })
            now = 1199L
            assertTrue(gate.update(interruption))
            assertFalse(gate.permits(old))
            assertNull(gate.runningEpoch())
            now = 5000L
            assertTrue(gate.update(RootHealth.RUNNING))
            val resumed = checkNotNull(gate.runningEpoch())
            assertFalse(gate.permits(old))
            assertTrue(gate.permits(resumed))
            downstream.enterEpoch(resumed)
            assertEquals(1200L, downstream.remaining("hotspot", changed) { now })
            now += 1199L
            assertEquals(1L, downstream.remaining("hotspot", changed) { now })
            now++
            assertNull(downstream.remaining("hotspot", changed) { now })
        }
    }

    @Test fun armedCycleFailureBlocksTetherButDoesNotConfirmTerminalStop() {
        for (armed in listOf(false, true)) {
            val gate = RootTetherHealthGate(RootHealth.RUNNING)
            val confirmation = RootHealthConfirmation()
            val old = checkNotNull(gate.runningEpoch())
            val failed = RootHealth.CYCLE_FAILED.forObserver(armed)
            assertTrue(gate.update(failed))
            assertFalse(gate.permits(old))
            assertNull(gate.runningEpoch())
            assertFalse(confirmation.observe(failed))
            assertEquals(!armed, confirmation.observe(failed))
            assertFalse(confirmation.observe(RootHealth.RUNNING))
            assertTrue(gate.update(RootHealth.RUNNING))
            assertFalse(gate.permits(old))
            assertTrue(gate.permits(checkNotNull(gate.runningEpoch())))
            assertFalse(confirmation.observe(RootHealth.ABSENT))
            assertTrue(confirmation.observe(RootHealth.FAILED))
        }
    }
}
