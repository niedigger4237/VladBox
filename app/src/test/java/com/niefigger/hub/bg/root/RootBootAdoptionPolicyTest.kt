package com.niefigger.hub.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootBootAdoptionPolicyTest {
    @Test fun runningSessionIsConnected() {
        assertEquals(false, RootBootAdoptionPolicy.waiting(RootHealth.RUNNING, false))
        assertEquals(false, RootBootAdoptionPolicy.waiting(RootHealth.RUNNING, true))
    }
    @Test fun pausedSessionNeedsNativePolicy() {
        assertEquals(true, RootBootAdoptionPolicy.waiting(RootHealth.INACTIVE, true))
        assertNull(RootBootAdoptionPolicy.waiting(RootHealth.INACTIVE, false))
    }
    @Test fun pendingReloadPreservesVerifiedWaitingOrRunning() {
        assertEquals(true, RootBootAdoptionPolicy.restartWaiting(true, true, true))
        assertEquals(false, RootBootAdoptionPolicy.restartWaiting(true, true, false))
    }

    @Test fun manualStopVetoesQueuedReload() {
        assertNull(RootBootAdoptionPolicy.restartWaiting(false, true, true))
        assertNull(RootBootAdoptionPolicy.restartWaiting(false, true, false))
    }

    @Test fun pendingReloadNeverStartsAfterUnknownStateOrFailedCleanup() {
        assertNull(RootBootAdoptionPolicy.restartWaiting(true, true, null))
        assertNull(RootBootAdoptionPolicy.restartWaiting(true, false, true))
        assertNull(RootBootAdoptionPolicy.restartWaiting(true, false, false))
    }

    @Test fun uncertainOrTerminalSessionIsNeverAdopted() {
        for (health in listOf(RootHealth.UNKNOWN, RootHealth.TRANSITIONING, RootHealth.ABSENT, RootHealth.FAILED)) {
            assertNull(RootBootAdoptionPolicy.waiting(health, true))
            assertNull(RootBootAdoptionPolicy.waiting(health, false))
        }
    }

    @Test fun protocolStatusMustMatchOwnedSessionBeforeAdoption() {
        val raw = """{"protocolVersion":2,"requestId":"status","result":{"code":"ok","snapshot":{"owner":"asteriskbox","supervisorPid":123,"mode":"tun","phase":"running"}}}"""
        val result = parseRootControlResult(raw, "status")
        assertNotNull(result)
        assertEquals(false, RootBootAdoptionPolicy.waiting(
            RootHealth.parse(result, "asteriskbox", 123, "tun"), false))
        for (health in listOf(
            RootHealth.parse(result, "other", 123, "tun"),
            RootHealth.parse(result, "asteriskbox", 124, "tun"),
            RootHealth.parse(result, "asteriskbox", 123, "bpf2socks"),
            RootHealth.parse(parseRootControlResult(raw, "shutdown"), "asteriskbox", 123, "tun")
        )) {
            assertEquals(RootHealth.UNKNOWN, health)
            assertNull(RootBootAdoptionPolicy.waiting(health, true))
            assertNull(RootBootAdoptionPolicy.waiting(health, false))
        }
    }

    @Test fun verifiedNativePolicyStatesAreRequiredForWaitingAdoption() {
        val error = ""","error":{"code":"child-exited","component":"core","message":"required core exited"}"""
        for ((phase, failure) in listOf("paused" to "", "stopped" to "", "stopped" to error)) {
            val raw = """{"protocolVersion":2,"requestId":"status","result":{"code":"ok","snapshot":{"owner":"asteriskbox","supervisorPid":123,"mode":"tun","phase":"$phase"$failure}}}"""
            val result = parseRootControlResult(raw, "status")
            assertNotNull(result)
            val health = RootHealth.parse(result, "asteriskbox", 123, "tun")
            assertEquals(if (failure.isEmpty()) RootHealth.INACTIVE else RootHealth.CYCLE_FAILED, health)
            assertEquals(true, RootBootAdoptionPolicy.waiting(health, true))
            assertNull(RootBootAdoptionPolicy.waiting(health, false))
            assertNull(RootBootAdoptionPolicy.restartWaiting(false, true,
                RootBootAdoptionPolicy.waiting(health, true)))
        }
    }

    @Test fun failedCycleRequiresArmedPolicyForAdoption() {
        assertEquals(true, RootBootAdoptionPolicy.waiting(RootHealth.CYCLE_FAILED, true))
        assertNull(RootBootAdoptionPolicy.waiting(RootHealth.CYCLE_FAILED, false))
    }

    @Test fun reloadAdmissionRequiresAllCleanupAndRestartEvidence() {
        for (requested in listOf(false, true))
            for (cleaned in listOf(false, true))
                for (waiting in listOf(null, false, true))
                    assertEquals(if (requested && cleaned) waiting else null,
                        RootBootAdoptionPolicy.restartWaiting(requested, cleaned, waiting))
    }
}
