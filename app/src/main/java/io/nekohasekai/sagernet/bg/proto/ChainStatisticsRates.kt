package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.fmt.ChainStatisticsConfig

internal data class ChainHopStatistics(
    val source: ChainStatisticsConfig.Source,
    val total: ChainStatisticsSnapshotPolicy.Bytes?,
    val bytesPerSecond: ChainStatisticsSnapshotPolicy.Bytes?,
)

internal data class ChainStatisticsFrame(
    val sessionId: Long,
    val profileId: Long,
    val sampledAtMillis: Long,
    val hops: List<ChainHopStatistics>,
)

/** Screen-owned accumulator. One instance per session and chain; no I/O, timer,
 * traffic ledger, or persisted totals. Call sequentially from the screen's owner.
 * Totals are the native lifetime counters, not a sum of physical chain hops. */
internal class ChainStatisticsRates(private val sessionId: Long, private val profileId: Long) {
    private var previous: ChainStatisticsSnapshot? = null
    private var lastAcceptedAt: Long? = null

    fun reset() {
        previous = null
        lastAcceptedAt = null
    }

    fun update(snapshot: ChainStatisticsSnapshot?): ChainStatisticsFrame? {
        if (snapshot == null) {
            // A failed request invalidates the rate baseline, not the session watermark.
            previous = null
            return null
        }
        if (sessionId <= 0 || profileId <= 0 || snapshot.sessionId != sessionId ||
            snapshot.profileId != profileId || snapshot.sampledAtMillis < 0 ||
            lastAcceptedAt?.let { snapshot.sampledAtMillis <= it } == true) return null

        val prior = previous?.takeIf { it.sources == snapshot.sources }
        val elapsed = prior?.let { snapshot.sampledAtMillis - it.sampledAtMillis }
        val usableInterval = elapsed != null && elapsed in MIN_INTERVAL_MS..MAX_INTERVAL_MS
        val hops = snapshot.sources.map { source ->
            val key = source.key
            val current = key?.let { snapshot.counters[it] }?.takeIf { it.rx >= 0 && it.tx >= 0 }
            val old = key?.let { prior?.counters?.get(it) }?.takeIf { it.rx >= 0 && it.tx >= 0 }
            // A decrease in either direction means reset/recreation: do not mix epochs.
            val speed = if (usableInterval && current != null && old != null &&
                current.rx >= old.rx && current.tx >= old.tx) {
                ChainStatisticsSnapshotPolicy.Bytes(
                    rate(current.rx - old.rx, elapsed!!),
                    rate(current.tx - old.tx, elapsed!!),
                )
            } else null
            ChainHopStatistics(source, current, speed)
        }
        previous = snapshot
        lastAcceptedAt = snapshot.sampledAtMillis
        return ChainStatisticsFrame(sessionId, profileId, snapshot.sampledAtMillis, hops)
    }

    private fun rate(delta: Long, elapsed: Long): Long {
        // Divide before multiplying to avoid overflow for large native counters.
        val whole = delta / elapsed
        val fraction = (delta % elapsed) * 1000L / elapsed
        if (whole > (Long.MAX_VALUE - fraction) / 1000L) return Long.MAX_VALUE
        return whole * 1000L + fraction
    }

    private companion object {
        const val MIN_INTERVAL_MS = 250L
        const val MAX_INTERVAL_MS = 5_000L
    }
}
