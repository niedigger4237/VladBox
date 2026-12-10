package com.niefigger.hub.ui.compose

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.niefigger.hub.R
import kotlinx.coroutines.flow.StateFlow
import android.text.format.Formatter

fun installAssetsPanel(host: ComposeView, count: StateFlow<Int>, bytes: StateFlow<Long>, loading: StateFlow<Boolean>, query: StateFlow<String>,
    update: () -> Unit, download: () -> Unit, search: (String) -> Unit) {
    host.setContent {
        HubTheme {
            val n by count.collectAsState()
            val size by bytes.collectAsState()
            val busy by loading.collectAsState()
            val q by query.collectAsState()
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(stringResource(R.string.editor_geodata_srs), style = MaterialTheme.typography.titleLarge)
                        Text(pluralStringResource(R.plurals.srs_rule_sets_size, n, n, Formatter.formatFileSize(LocalContext.current, size)))
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = update, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.editor_update_all)) }
                            OutlinedButton(onClick = download, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.editor_download)) }
                        }
                    }
                }
                OutlinedTextField(q, search, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.editor_search_srs)) }, singleLine = true)
            }
        }
    }
}

fun installAssetTile(host: ComposeView, name: String, version: String, size: String, busy: Boolean, canUpdate: Boolean, assignSource: () -> Unit, update: () -> Unit) {
    host.setContent {
        HubTheme {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_baseline_layers_24), null)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.SemiBold)
                            Text(version, style = MaterialTheme.typography.bodySmall)
                            Text(size, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_installed), color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.weight(1f))
                        if (canUpdate) TextButton(onClick = update) { Text(stringResource(R.string.editor_update)) }
                        var expanded by remember(name) { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { expanded = true }) { Icon(painterResource(R.drawable.ic_baseline_more_vert_24), stringResource(R.string.ui_more_options)) }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.editor_assign_source)) }, onClick = { expanded = false; assignSource() })
                            }
                        }
                    }
                }
            }
        }
    }
}
