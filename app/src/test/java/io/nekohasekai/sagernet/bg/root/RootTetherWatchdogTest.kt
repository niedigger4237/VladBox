package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootTetherWatchdogTest {
    private class Fixture(initial: RootHealth) {
        val gate = RootTetherHealthGate(initial)
        val scheduled = mutableListOf<Long>()
        val cancelled = mutableListOf<Long>()
        val watchdog = RootTetherWatchdog { epoch ->
            scheduled.add(epoch)
            val cancel: () -> Unit = { cancelled.add(epoch) }
            cancel
        }

        fun start() = watchdog.update(gate.runningEpoch())
        fun health(value: RootHealth) {
            if (gate.update(value)) watchdog.update(gate.runningEpoch())
        }
        fun tick(epoch: Long) = watchdog.accepts(epoch) && gate.permits(epoch)
    }

    @Test fun waitingStartDoesNotScheduleUntilRunning() {
        val f = Fixture(RootHealth.INACTIVE)
        f.start()
        assertTrue(f.scheduled.isEmpty())
        f.health(RootHealth.TRANSITIONING)
        assertTrue(f.scheduled.isEmpty())
        f.health(RootHealth.RUNNING)
        val epoch = checkNotNull(f.gate.runningEpoch())
        assertEquals(listOf(epoch), f.scheduled)
        assertTrue(f.tick(epoch))
        f.health(RootHealth.RUNNING)
        assertEquals(listOf(epoch), f.scheduled)
        assertTrue(f.cancelled.isEmpty())
    }

    @Test fun pauseAndResumeCancelOldEpochAndRejectLateTick() {
        val f = Fixture(RootHealth.RUNNING)
        f.start()
        val old = checkNotNull(f.gate.runningEpoch())
        f.health(RootHealth.INACTIVE)
        assertEquals(listOf(old), f.cancelled)
        assertFalse(f.tick(old))
        f.health(RootHealth.RUNNING)
        val next = checkNotNull(f.gate.runningEpoch())
        assertEquals(listOf(old, next), f.scheduled)
        assertFalse(f.tick(old))
        assertTrue(f.tick(next))
    }

    @Test fun unknownAndTerminalStatesDisarmAndCloseCannotRearm() {
        for (state in RootHealth.values().filter { it != RootHealth.RUNNING }) {
            val f = Fixture(RootHealth.RUNNING)
            f.start()
            val old = checkNotNull(f.gate.runningEpoch())
            f.health(state)
            assertFalse(f.tick(old))
            assertEquals(listOf(old), f.cancelled)
            f.watchdog.close()
            f.health(RootHealth.RUNNING)
            assertEquals(listOf(old), f.scheduled)
            assertFalse(f.tick(checkNotNull(f.gate.runningEpoch())))
        }
    }

    @Test fun closeCancelsActiveTimerExactlyOnce() {
        val f = Fixture(RootHealth.RUNNING)
        f.start()
        val epoch = checkNotNull(f.gate.runningEpoch())
        f.watchdog.close()
        f.watchdog.close()
        f.start()
        assertEquals(listOf(epoch), f.scheduled)
        assertEquals(listOf(epoch), f.cancelled)
        assertFalse(f.tick(epoch))
        assertEquals(15L, RootTetherWatchdog.INTERVAL_SECONDS)
    }
}
