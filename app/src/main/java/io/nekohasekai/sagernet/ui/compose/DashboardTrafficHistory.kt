package io.nekohasekai.sagernet.ui.compose

data class DashboardTrafficSample(val elapsedMs: Long, val rx: Long, val tx: Long)

/** Monotonic, bounded speed history. No background polling and no fabricated samples. */
internal object DashboardTrafficHistory {
    const val WINDOW_MS = 60_000L
    private const val GAP_MS = 3000L
    private const val MAX_SAMPLES = 120

    fun sameSession(previous: Long, current: Long): Boolean = previous > 0L && previous == current

    fun accepts(expected: Long, received: Long, lastSampleMs: Long?, sampledAtMs: Long): Boolean =
        sameSession(expected, received) && sampledAtMs > 0L &&
            (lastSampleMs == null || sampledAtMs > lastSampleMs)

    fun visible(samples: List<DashboardTrafficSample>, now: Long): List<DashboardTrafficSample> =
        samples.filter { it.elapsedMs in (now - WINDOW_MS)..now }

    fun append(samples: List<DashboardTrafficSample>, now: Long, rx: Long, tx: Long): List<DashboardTrafficSample> {
        val recent = visible(samples, now)
        val sample = DashboardTrafficSample(now, rx.coerceAtLeast(0), tx.coerceAtLeast(0))
        val previous = recent.lastOrNull()
        // Coalesce duplicate/sub-second callbacks while retaining actual timing.
        val kept = if (previous != null && now / 1000 == previous.elapsedMs / 1000) recent.dropLast(1) else recent
        return (kept + sample).takeLast(MAX_SAMPLES)
    }

    /** Merge a resume snapshot with live callbacks received while Binder was in flight. */
    fun merge(samples: List<DashboardTrafficSample>, packed: LongArray, now: Long): List<DashboardTrafficSample> {
        if (packed.size % 3 != 0 || packed.size > MAX_SAMPLES * 3) return samples
        val restored = (packed.indices step 3).map { i ->
            DashboardTrafficSample(packed[i], packed[i + 1].coerceAtLeast(0), packed[i + 2].coerceAtLeast(0))
        }
        val ordered = visible(restored + samples, now)
            .filter { it.elapsedMs > 0L }
            .sortedBy { it.elapsedMs }
        // Last actual measurement wins within each second, including a live
        // callback at exactly the same timestamp as a snapshot measurement.
        return ordered.associateBy { it.elapsedMs / 1000 }.values.toList().takeLast(MAX_SAMPLES)
    }

    fun position(timestamp: Long, now: Long): Float =
        (1f - (now - timestamp).toFloat() / WINDOW_MS).coerceIn(0f, 1f)

    fun segments(samples: List<DashboardTrafficSample>): List<List<DashboardTrafficSample>> {
        val result = mutableListOf<MutableList<DashboardTrafficSample>>()
        for (sample in samples) {
            val previous = result.lastOrNull()?.lastOrNull()
            if (previous == null || sample.elapsedMs - previous.elapsedMs > GAP_MS)
                result.add(mutableListOf(sample))
            else result.last().add(sample)
        }
        return result
    }
}
