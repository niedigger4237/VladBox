package com.niefigger.hub.bg.proto

import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.UserAutoSelectStore
import com.niefigger.hub.fmt.ConfigBuildResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Exactly one route counter per logical outbound, never the supervisor's aggregate /traffic. */
internal class RootSelectionTraffic(config: ConfigBuildResult) {
    private val owners = config.trafficMap.mapNotNull { (tag, profiles) ->
        val owner = profiles.singleOrNull()?.takeIf { it.id in config.userSelectionDigests }
        owner?.let { "route:$tag" to it }
    }.toMap()
    private val cursors = owners.mapValues { Cursor() }

    internal class Cursor {
        private var previous = ChainStatisticsSnapshotPolicy.Bytes(0, 0)
        fun consume(next: ChainStatisticsSnapshotPolicy.Bytes, persist: (Long, Long) -> Unit) {
            // Absolute counters survive reconnects to the API. A restarted core resets both.
            val reset = next.rx < previous.rx || next.tx < previous.tx
            val rx = if (reset) next.rx else next.rx - previous.rx
            val tx = if (reset) next.tx else next.tx - previous.tx
            if (rx > 0 || tx > 0) persist(rx, tx)
            previous = next
        }
    }

    /** Single IO owner, joined before the final read. A missing counter is never a synthetic zero. */
    suspend fun sample() {
        try {
            if (owners.isEmpty() || !DataStore.profileTrafficStatistics) return
            val counts = withTimeoutOrNull(1800L) {
                ChainStatisticsSnapshotPolicy.decodeCounters(
                    clashRequest("nf/chain-stats", readTimeoutMs = 1200), owners.keys)
            } ?: return
            for ((key, value) in counts) {
                val profile = owners.getValue(key)
                cursors.getValue(key).consume(value) { rx, tx ->
                    UserAutoSelectStore.credit(profile, rx, tx)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A missing control endpoint must not prevent native shutdown.
        }
    }
}
