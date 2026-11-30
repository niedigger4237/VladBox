package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.fmt.ChainStatisticsConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ChainStatisticsSnapshot(
    val sessionId: Long,
    val profileId: Long,
    val sampledAtMillis: Long,
    val sources: List<ChainStatisticsConfig.Source>,
    val counters: Map<String, ChainStatisticsSnapshotPolicy.Bytes>,
    val labels: List<ChainStatisticsSnapshotPolicy.HopLabel> = emptyList(),
)

/** One demand-driven request, using the existing cancellable authenticated local
 * control client. No polling job, persistence, or traffic-ledger writes. */
internal suspend fun readChainStatistics(
    service: ISagerNetService, sessionId: Long, profileId: Long,
): ChainStatisticsSnapshot? {
    if (sessionId <= 0L || profileId <= 0L) return null
    suspend fun plan(): String = withContext(Dispatchers.IO) {
        service.getChainStatisticsPlan(sessionId, profileId)
    }
    return try {
        withTimeoutOrNull(4_000L) {
            val before = plan()
            coroutineContext.ensureActive()
            val sources = ChainStatisticsSnapshotPolicy.decodePlan(before) ?: return@withTimeoutOrNull null
            val labels = ChainStatisticsSnapshotPolicy.decodeLabels(before, sources.size) ?: return@withTimeoutOrNull null
            val keys = sources.mapNotNull { it.key }.toSet()
            val counts = if (keys.isEmpty()) emptyMap() else {
                val json = clashRequest("nf/chain-stats", readTimeoutMs = 1500).toString()
                ChainStatisticsSnapshotPolicy.decodeCounters(json, keys) ?: return@withTimeoutOrNull null
            }
            val sampledAt = android.os.SystemClock.elapsedRealtime()
            // Discard stale replies after service stop, rebuild or a changed plan.
            if (plan() != before) return@withTimeoutOrNull null
            coroutineContext.ensureActive()
            ChainStatisticsSnapshot(sessionId, profileId, sampledAt, sources, counts, labels)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
