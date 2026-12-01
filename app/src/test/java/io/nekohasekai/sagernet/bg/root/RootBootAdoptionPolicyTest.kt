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
    @Test fun uncertainOrTerminalSessionIsNeverAdopted() {
        for (health in listOf(RootHealth.UNKNOWN, RootHealth.TRANSITIONING, RootHealth.ABSENT, RootHealth.FAILED)) {
            assertNull(RootBootAdoptionPolicy.waiting(health, true))
            assertNull(RootBootAdoptionPolicy.waiting(health, false))
        }
    }
}
