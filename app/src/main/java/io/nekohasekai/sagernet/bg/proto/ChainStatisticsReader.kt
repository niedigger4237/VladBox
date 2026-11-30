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

/** One instance per visible dialog, binder, session and active profile.
 * The service's generated plan is immutable for that core session. The caller
 * checks the active profile/session before and after EVERY read, including
 * cached reads; discard this reader on any owner or profile change. */
internal class ChainStatisticsReader(private val sessionId: Long, private val profileId: Long) {
    private val planCache = ChainStatisticsPlanCache()

    suspend fun read(service: ISagerNetService): ChainStatisticsSnapshot? {
        if (sessionId <= 0L || profileId <= 0L) return null
        return try {
            withTimeoutOrNull(4_000L) {
                val plan = planCache.resolve {
                    withContext(Dispatchers.IO) {
                        service.getChainStatisticsPlan(sessionId, profileId)
                    }
                } ?: return@withTimeoutOrNull null
                coroutineContext.ensureActive()
                val counts = if (plan.keys.isEmpty()) emptyMap() else {
                    val json = clashRequest("nf/chain-stats", readTimeoutMs = 1500)
                    withContext(Dispatchers.Default) {
                        ChainStatisticsSnapshotPolicy.decodeCounters(json, plan.keys)
                    } ?: return@withTimeoutOrNull null
                }
                val sampledAt = android.os.SystemClock.elapsedRealtime()
                coroutineContext.ensureActive()
                ChainStatisticsSnapshot(sessionId, profileId, sampledAt, plan.sources, counts, plan.labels)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

/** Holds only one successfully decoded plan. Never cache an invalid response. */
internal class ChainStatisticsPlanCache {
    data class Plan(
        val sources: List<ChainStatisticsConfig.Source>,
        val labels: List<ChainStatisticsSnapshotPolicy.HopLabel>,
        val keys: Set<String>,
    )

    private var cached: Plan? = null

    suspend fun resolve(fetch: suspend () -> String): Plan? {
        cached?.let { return it }
        val json = fetch()
        val plan = withContext(Dispatchers.Default) {
            val sources = ChainStatisticsSnapshotPolicy.decodePlan(json) ?: return@withContext null
            val labels = ChainStatisticsSnapshotPolicy.decodeLabels(json, sources.size) ?: return@withContext null
            Plan(sources, labels, sources.mapNotNull { it.key }.toSet())
        } ?: return null
        coroutineContext.ensureActive()
        cached = plan
        return plan
    }
}
