package com.niefigger.hub.bg.root

import com.niefigger.hub.bg.BaseService.State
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

    @Test fun reloadWaitsThroughNullSnapshotBeforeNativeReadiness() {
        fun response(json: String) = com.google.gson.JsonParser.parseString(json).asJsonObject
        for (raw in listOf(
            """{"code":"not_running","snapshot":null}""",
            """{"code":"ok","snapshot":null}""",
            """{"code":"ok"}""",
            """{"code":"ok","snapshot":[]}""",
            """{"code":"ok","snapshot":"invalid"}""",
            """{"code":"ok","snapshot":{"phase":null}}"""
        )) {
            val status = response(raw)
            val health = RootHealth.parse(status, "asteriskbox", expectedMode = "bpf2socks")
            assertTrue(health == RootHealth.ABSENT || health == RootHealth.UNKNOWN)
            assertNull(RootHealth.snapshotPhase(status))
            assertFalse(RootLifecyclePolicy.readyWaiting(true, true, health,
                RootHealth.snapshotPhase(status), fullCycle = true))
        }
        for (phase in listOf("running", "paused", "stopped")) {
            val status = response("""{"code":"ok","snapshot":{"owner":"asteriskbox","supervisorPid":123,"mode":"bpf2socks","phase":"$phase"}}""")
            val health = RootHealth.parse(status, "asteriskbox", expectedMode = "bpf2socks")
            assertEquals(phase, RootHealth.snapshotPhase(status))
            assertEquals(phase != "running", RootLifecyclePolicy.readyWaiting(true, true,
                health, RootHealth.snapshotPhase(status), fullCycle = true))
            if (phase == "running") assertEquals(RootHealth.RUNNING, health)
        }
    }

    @Test fun armedPolicyProjectsOnlyVerifiedPauseFailureOrResume() {
        for (health in RootHealth.values()) {
            assertEquals(
                if (health in listOf(RootHealth.INACTIVE, RootHealth.CYCLE_FAILED)) State.Waiting else null,
                RootLifecyclePolicy.observedTransition(State.Connected, health)
            )
            assertEquals(
                if (health == RootHealth.RUNNING) State.Connected else null,
                RootLifecyclePolicy.observedTransition(State.Waiting, health)
            )
        }
    }

    @Test fun observedPolicyNeverChangesOtherAndroidLifecycleStates() {
        for (state in listOf(State.Idle, State.Connecting, State.Stopping, State.Stopped))
            for (health in RootHealth.values())
                assertNull(RootLifecyclePolicy.observedTransition(state, health))
    }
}
