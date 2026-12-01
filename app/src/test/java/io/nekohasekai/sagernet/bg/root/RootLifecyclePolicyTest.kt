package io.nekohasekai.sagernet.bg.root

import io.nekohasekai.sagernet.bg.BaseService.State
import org.junit.Assert.*
import org.junit.Test

class RootLifecyclePolicyTest {
    @Test fun nativePauseWinsOverStaleConnectedStateDuringProfileSwitch() {
        assertEquals(true, RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.INACTIVE))
        assertEquals(false, RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.RUNNING))
        assertNull(RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.TRANSITIONING))
        assertNull(RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.UNKNOWN))
        assertNull(RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.FAILED))
        assertNull(RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.ABSENT))
    }

    @Test fun preservesIntentDuringReload() {
        assertEquals(true, RootLifecyclePolicy.restartWaiting(State.Waiting, false))
        assertEquals(false, RootLifecyclePolicy.restartWaiting(State.Connected, true))
        assertEquals(true, RootLifecyclePolicy.restartWaiting(State.Connecting, true))
        assertNull(RootLifecyclePolicy.restartWaiting(State.Connecting, null))
        assertNull(RootLifecyclePolicy.restartWaiting(State.Stopping, true))
    }

    @Test fun doesNotResumeWaitingWithoutStartConditionOrAfterModeChange() {
        assertFalse(RootLifecyclePolicy.canRestart(true, false, true))
        assertFalse(RootLifecyclePolicy.canRestart(false, true, false))
        assertTrue(RootLifecyclePolicy.canRestart(true, true, true))
        assertTrue(RootLifecyclePolicy.canRestart(false, false, true))
    }

    @Test fun policyPauseDuringStartupIsReadyButInitialStoppedIsNot() {
        assertTrue(RootLifecyclePolicy.readyWaiting(false, true, RootHealth.INACTIVE, "paused"))
        assertFalse(RootLifecyclePolicy.readyWaiting(false, true, RootHealth.INACTIVE, "stopped"))
        assertFalse(RootLifecyclePolicy.readyWaiting(false, false, RootHealth.INACTIVE, "paused"))
        assertTrue(RootLifecyclePolicy.readyWaiting(true, true, RootHealth.INACTIVE, "stopped"))
        assertFalse(RootLifecyclePolicy.readyWaiting(true, true, RootHealth.FAILED, "failed"))
        assertFalse(RootLifecyclePolicy.readyWaiting(true, false, RootHealth.INACTIVE, "stopped"))
        assertFalse(RootLifecyclePolicy.readyWaiting(true, true, RootHealth.INACTIVE, null))
    }

    @Test fun fullCycleCanStopDuringStartupWithoutBeingTreatedAsFailed() {
        assertTrue(RootLifecyclePolicy.readyWaiting(false, true, RootHealth.INACTIVE, "stopped", fullCycle = true))
        assertFalse(RootLifecyclePolicy.readyWaiting(false, false, RootHealth.INACTIVE, "stopped", fullCycle = true))
        assertFalse(RootLifecyclePolicy.readyWaiting(false, true, RootHealth.CYCLE_FAILED, "stopped", fullCycle = true))
        assertFalse(RootLifecyclePolicy.readyWaiting(false, true, RootHealth.TRANSITIONING, "stopping", fullCycle = true))
    }

    @Test fun explicitReloadOfFailedResidentCycleKeepsWaiting() {
        assertEquals(true, RootLifecyclePolicy.verifiedRestartWaiting(RootHealth.CYCLE_FAILED))
        assertFalse(RootLifecyclePolicy.readyWaiting(false, true, RootHealth.CYCLE_FAILED, "stopped"))
    }
}
