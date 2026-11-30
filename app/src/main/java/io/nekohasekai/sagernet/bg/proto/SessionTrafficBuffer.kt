package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.ui.compose.DashboardTrafficHistory
import io.nekohasekai.sagernet.ui.compose.DashboardTrafficSample

/** Service-owned, bounded history of existing speed measurements. No timers or I/O. */
internal class SessionTrafficBuffer {
    private var sessionId = 0L
    private var samples = emptyList<DashboardTrafficSample>()

    @Synchronized
    fun setSession(id: Long) {
        if (!DashboardTrafficHistory.sameSession(sessionId, id)) {
            sessionId = id
            samples = emptyList()
        }
    }

    @Synchronized
    fun record(id: Long, at: Long, rx: Long, tx: Long) {
        if (DashboardTrafficHistory.accepts(sessionId, id, samples.lastOrNull()?.elapsedMs, at)) {
            samples = DashboardTrafficHistory.append(samples, at, rx, tx)
        }
    }

    /** Packed timestamp/rx/tx triples; bounded well below the Binder transaction limit. */
    @Synchronized
    fun snapshot(id: Long, now: Long): LongArray {
        if (!DashboardTrafficHistory.sameSession(sessionId, id)) return LongArray(0)
        val recent = DashboardTrafficHistory.visible(samples, now)
        return LongArray(recent.size * 3).also { out ->
            recent.forEachIndexed { index, sample ->
                out[index * 3] = sample.elapsedMs
                out[index * 3 + 1] = sample.rx
                out[index * 3 + 2] = sample.tx
            }
        }
    }
}
