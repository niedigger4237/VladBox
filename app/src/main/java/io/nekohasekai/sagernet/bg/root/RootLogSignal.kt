package io.nekohasekai.sagernet.bg.root

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Coalesced file-change hints, not a queue of log records.
 * A full read reconciles hints received before it starts. Hints arriving
 * during the read must remain available for the following wait. */
internal class RootLogSignal {
    private val signal = Semaphore(0)

    @Synchronized
    fun changed() {
        if (signal.availablePermits() == 0) signal.release()
    }

    fun beforeRead() {
        signal.drainPermits()
    }

    fun await(timeoutMs: Long): Boolean =
        signal.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)
}
