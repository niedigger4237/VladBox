package com.niefigger.hub.ui.dashboard

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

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
                Text(stringResource(R.string.ui_proxy_chain), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.ui_per_hop_traffic), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { open = true }) { Text(stringResource(R.string.ui_statistics)) }
        }
    }
    if (open) ChainStatisticsDialog(sessionId, service, onDismiss = { open = false })
}

@Composable
private fun ChainStatisticsDialog(sessionId: Long, service: () -> IHubService?, onDismiss: () -> Unit) {
    val currentService by rememberUpdatedState(service)
    var hops by remember(sessionId) { mutableStateOf<List<ChainHopStatistics>?>(null) }
    var labels by remember(sessionId) { mutableStateOf(emptyList<ChainStatisticsSnapshotPolicy.HopLabel>()) }
    val loadingLabel = stringResource(R.string.ui_loading)
    val unavailableLabel = stringResource(R.string.ui_statistics_unavailable)
    val serviceLabel = stringResource(R.string.ui_service_unavailable)
    val inactiveLabel = stringResource(R.string.ui_no_active_managed_chain)
    val changedLabel = stringResource(R.string.ui_active_chain_changed)
    var status by remember(sessionId, loadingLabel) { mutableStateOf(loadingLabel) }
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
                    status = serviceLabel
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
                        status = inactiveLabel
                        outcome = ChainStatisticsPollingPolicy.Outcome.UNAVAILABLE
                    } else {
                        val sample = reader?.read(binder)
                        val confirmed = withContext(Dispatchers.IO) { binder.getActiveChainProfileId(sessionId) }
                        coroutineContext.ensureActive()
                        if (currentService() !== binder || confirmed != id) {
                            hops = null; labels = emptyList(); rates = null; reader = null; activeId = 0L
                            status = changedLabel
                            cadence.reset()
                            outcome = ChainStatisticsPollingPolicy.Outcome.CHANGED
                        } else {
                            val frame = rates?.update(sample)
                            hops = frame?.hops
                            labels = sample?.labels.orEmpty()
                            status = if (frame == null) unavailableLabel else ""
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
                status = unavailableLabel
            }
            delay(cadence.nextDelay(outcome))
        }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ui_proxy_chain_statistics)) },
        text = {
            val current = hops
            if (current == null) {
                Text(status, style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ui_device_ingress_exit_destination),
                        style = MaterialTheme.typography.labelMedium)
                    Text(stringResource(R.string.ui_counters_measure_different_boundaries_do_not_add_them_together),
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
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_close)) } })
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
        ChainStatisticsConfig.Kind.ROUTED_PAYLOAD -> stringResource(R.string.ui_routed_payload)
        ChainStatisticsConfig.Kind.EXTERNAL_MAPPING -> stringResource(R.string.ui_external_forwarding)
        ChainStatisticsConfig.Kind.WIREGUARD_DATAGRAM -> stringResource(R.string.ui_wireguard_datagrams)
        ChainStatisticsConfig.Kind.WIREGUARD_PEER -> stringResource(R.string.ui_wireguard_peer_traffic)
        ChainStatisticsConfig.Kind.UNAVAILABLE -> "N/A"
    }
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${index + 1}. ${label?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.dashboard_hop)}",
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(label?.protocol?.takeIf { it.isNotBlank() }, kind).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            if (hop.source.kind == ChainStatisticsConfig.Kind.UNAVAILABLE) {
                Text(stringResource(R.string.ui_n_a_counter_not_supported), style = MaterialTheme.typography.bodySmall)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.ui_download_label), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text(rxSpeed, style = MaterialTheme.typography.titleSmall, color = colors.primary)
                        Text(stringResource(R.string.ui_total) + rxTotal, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.ui_upload_label), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text(txSpeed, style = MaterialTheme.typography.titleSmall, color = colors.tertiary)
                        Text(stringResource(R.string.ui_total) + txTotal, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
