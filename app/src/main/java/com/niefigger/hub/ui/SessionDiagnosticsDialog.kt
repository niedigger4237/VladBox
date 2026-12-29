package com.niefigger.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.niefigger.hub.R
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SessionDiagnosticsDialog(
    presentation: SessionDiagnosticPresentation?,
    busy: Boolean,
    onRefresh: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.session_diag_title)) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.session_diag_disclaimer), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    onClick = onShare,
                    enabled = SessionDiagnosticReport.canShare(presentation, busy),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.session_diag_share)) }
                val snapshot = presentation?.snapshot
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (presentation?.stale == true) {
                    Text(stringResource(R.string.session_diag_stale))
                } else if (snapshot != null) {
                    presentation?.checkedAtMillis?.let { checkedAt ->
                        val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(checkedAt))
                        Text(stringResource(R.string.session_diag_last_checked, time),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    when (snapshot.result) {
                        "sampled" -> snapshot.items.forEachIndexed { index, item ->
                            HorizontalDivider()
                            Text("${if (item.kind == "masque") "MASQUE" else "WireGuard"} · ${index + 1}",
                                style = MaterialTheme.typography.titleSmall)
                            val state = when (item.state) {
                                "session_published", "sampled" -> R.string.session_diag_sampled
                                "connecting" -> R.string.session_diag_connecting
                                "retry_wait" -> R.string.session_diag_retry
                                "partial" -> R.string.session_diag_partial
                                "busy" -> R.string.session_diag_busy
                                "no_session" -> R.string.session_diag_no_session
                                "cancelled" -> R.string.session_diag_cancelled
                                "transport_not_ready", "outbound_pending" -> R.string.session_diag_pending
                                else -> R.string.session_diag_unavailable
                            }
                            Text(stringResource(state))
                            // Keep the allowlisted native status visible for support.
                            Text(item.state, style = MaterialTheme.typography.bodySmall)
                            if (item.kind == "masque" && item.state in setOf("session_published", "connecting", "retry_wait", "no_session", "cancelled")) {
                                if (item.httpMajor != 0) Text("HTTP/${item.httpMajor}")
                                Text(stringResource(R.string.session_diag_failures, item.failures))
                            } else if (item.state == "sampled" || item.state == "partial") {
                                Text(stringResource(if (item.transportReady) R.string.session_diag_transport_ready
                                    else R.string.session_diag_pending))
                                Text(stringResource(R.string.session_diag_device, item.deviceState))
                                Text(stringResource(R.string.session_diag_peers, item.peers))
                                Text(stringResource(R.string.session_diag_peer_counts, item.none, item.handshaking,
                                    item.established, item.expired, item.unknown))
                            }
                        }
                        "root_unsupported" -> Text(stringResource(R.string.session_diag_root))
                        "no_targets" -> Text(stringResource(R.string.session_diag_no_targets))
                        "invalid_config" -> Text(stringResource(R.string.session_diag_invalid))
                        else -> Text(stringResource(R.string.session_diag_unavailable))
                    }
                    if (snapshot.truncated) Text(stringResource(R.string.session_diag_truncated))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRefresh, enabled = !busy) { Text(stringResource(R.string.group_update)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) } },
    )
}
