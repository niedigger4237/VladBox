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
}
