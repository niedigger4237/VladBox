package com.niefigger.hub.ui

import com.niefigger.hub.ui.dashboard.ChainStatisticsPollingPolicy
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.bg.proto.ChainHopStatistics
import com.niefigger.hub.bg.proto.ChainStatisticsRates
import com.niefigger.hub.bg.proto.ChainStatisticsSnapshotPolicy
import com.niefigger.hub.bg.proto.ChainStatisticsReader
import com.niefigger.hub.fmt.ChainStatisticsConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext

/** Read-only details; never opens the active profile editor. The parent
 * removes this composition on tab change, pause, disconnect or session change. */
@Composable
internal fun DashboardChainStatistics(sessionId: Long, service: () -> IHubService?) {
    var open by remember(sessionId) { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Proxy Chain", style = MaterialTheme.typography.titleMedium)
                Text("Per-hop traffic", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { open = true }) { Text("Statistics") }
        }
    }
    if (open) ChainStatisticsDialog(sessionId, service, onDismiss = { open = false })
}

@Composable
private fun ChainStatisticsDialog(sessionId: Long, service: () -> IHubService?, onDismiss: () -> Unit) {
    val currentService by rememberUpdatedState(service)
    var hops by remember(sessionId) { mutableStateOf<List<ChainHopStatistics>?>(null) }
    var labels by remember(sessionId) { mutableStateOf(emptyList<ChainStatisticsSnapshotPolicy.HopLabel>()) }
    var status by remember(sessionId) { mutableStateOf("Loading…") }
    LaunchedEffect(sessionId) {
        var activeId = 0L
        var rates: ChainStatisticsRates? = null
        var reader: ChainStatisticsReader? = null
        var bound: IHubService? = null
        val cadence = ChainStatisticsPollingPolicy()
        while (true) {
            coroutineContext.ensureActive()
            var outcome = ChainStatisticsPollingPolicy.Outcome.FAILURE
            try {
                val binder = currentService()
                if (binder == null) {
                    hops = null; labels = emptyList(); rates = null; reader = null; activeId = 0L; bound = null
                    status = "Service unavailable"
                } else {
                    val id = withContext(Dispatchers.IO) { binder.getActiveChainProfileId(sessionId) }
                    if (id != activeId || binder !== bound) {
                        hops = null; labels = emptyList()
                        activeId = id; bound = binder
                        cadence.reset()
                        rates = if (id > 0) ChainStatisticsRates(sessionId, id) else null
                        reader = if (id > 0) ChainStatisticsReader(sessionId, id) else null
                    }
                    if (id <= 0L) {
                        status = "No active managed chain"
                        outcome = ChainStatisticsPollingPolicy.Outcome.UNAVAILABLE
                    } else {
                        val sample = reader?.read(binder)
                        val confirmed = withContext(Dispatchers.IO) { binder.getActiveChainProfileId(sessionId) }
                        coroutineContext.ensureActive()
                        if (currentService() !== binder || confirmed != id) {
                            hops = null; labels = emptyList(); rates = null; reader = null; activeId = 0L
                            status = "Active chain changed"
                            cadence.reset()
                            outcome = ChainStatisticsPollingPolicy.Outcome.CHANGED
                        } else {
                            val frame = rates?.update(sample)
                            hops = frame?.hops
                            labels = sample?.labels.orEmpty()
                            status = if (frame == null) "Statistics unavailable" else ""
                            outcome = when {
                                frame == null -> ChainStatisticsPollingPolicy.Outcome.FAILURE
                                sample?.sources?.none { it.key != null } == true -> ChainStatisticsPollingPolicy.Outcome.UNAVAILABLE
                                sample?.counters.isNullOrEmpty() -> ChainStatisticsPollingPolicy.Outcome.FAILURE
                                else -> ChainStatisticsPollingPolicy.Outcome.LIVE
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                rates?.update(null)
                hops = null; labels = emptyList()
                status = "Statistics unavailable"
            }
            delay(cadence.nextDelay(outcome))
        }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Proxy Chain statistics") },
        text = {
            val current = hops
            if (current == null) {
                Text(status, style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Device → ingress → exit → destination",
                        style = MaterialTheme.typography.labelMedium)
                    Text("Counters measure different boundaries. Do not add them together.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(current) { index, hop ->
                            ChainHopCard(index, labels.getOrNull(index), hop)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable
private fun ChainHopCard(index: Int, label: ChainStatisticsSnapshotPolicy.HopLabel?, hop: ChainHopStatistics) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    fun format(value: Long?, speed: Boolean): String =
        value?.let { Formatter.formatShortFileSize(context, it) + if (speed) "/s" else "" } ?: "—"
    val rxSpeed = remember(context, hop.bytesPerSecond?.rx) { format(hop.bytesPerSecond?.rx, true) }
    val txSpeed = remember(context, hop.bytesPerSecond?.tx) { format(hop.bytesPerSecond?.tx, true) }
    val rxTotal = remember(context, hop.total?.rx) { format(hop.total?.rx, false) }
    val txTotal = remember(context, hop.total?.tx) { format(hop.total?.tx, false) }
    val kind = when (hop.source.kind) {
        ChainStatisticsConfig.Kind.ROUTED_PAYLOAD -> "Routed payload"
        ChainStatisticsConfig.Kind.EXTERNAL_MAPPING -> "External forwarding"
        ChainStatisticsConfig.Kind.WIREGUARD_DATAGRAM -> "WireGuard datagrams"
        ChainStatisticsConfig.Kind.WIREGUARD_PEER -> "WireGuard peer traffic"
        ChainStatisticsConfig.Kind.UNAVAILABLE -> "N/A"
    }
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${index + 1}. ${label?.name?.takeIf { it.isNotBlank() } ?: "Hop"}",
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(label?.protocol?.takeIf { it.isNotBlank() }, kind).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            if (hop.source.kind == ChainStatisticsConfig.Kind.UNAVAILABLE) {
                Text("N/A — counter not supported", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("↓ Download", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text(rxSpeed, style = MaterialTheme.typography.titleSmall, color = colors.primary)
                        Text("Total: " + rxTotal, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("↑ Upload", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text(txSpeed, style = MaterialTheme.typography.titleSmall, color = colors.tertiary)
                        Text("Total: " + txTotal, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
