package io.nekohasekai.sagernet.bg.root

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

    @Test fun failedCycleRequiresArmedPolicyForAdoption() {
        assertEquals(true, RootBootAdoptionPolicy.waiting(RootHealth.CYCLE_FAILED, true))
        assertNull(RootBootAdoptionPolicy.waiting(RootHealth.CYCLE_FAILED, false))
    }
}
