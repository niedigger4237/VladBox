package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootLogSignalTest {
    @Test fun previousReadHintsDoNotTriggerRedundantWakeup() {
        val signal = RootLogSignal()
        repeat(10) { signal.changed() }
        signal.beforeRead()
        assertFalse(signal.await(0L))
    }

    @Test fun changeDuringReadRemainsPendingForNextWait() {
        val signal = RootLogSignal()
        signal.beforeRead()
        signal.changed()
        assertTrue(signal.await(0L))
        assertFalse(signal.await(0L))
    }

    @Test fun burstIsCoalescedAndNewChangeCanWakeAgain() {
        val signal = RootLogSignal()
        repeat(1000) { signal.changed() }
        assertTrue(signal.await(0L))
        assertFalse(signal.await(0L))
        signal.changed()
        assertTrue(signal.await(0L))
    }

    @Test fun eventsDuringDebounceAreCoveredByFollowingRead() {
        val signal = RootLogSignal()
        signal.changed()
        assertTrue(signal.await(0L))
        signal.changed()
        signal.beforeRead()
        assertFalse(signal.await(0L))
        signal.changed()
        assertTrue(signal.await(0L))
    }
}
