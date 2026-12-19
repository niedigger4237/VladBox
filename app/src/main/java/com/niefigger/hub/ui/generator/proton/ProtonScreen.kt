package com.niefigger.hub.ui.generator.proton

import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.config.wireguard.proton.ProtonMasqueChain
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.config.wireguard.proton.ProtonImport
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.proton.ProtonTcpEndpointLookup
import com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.niefigger.hub.ui.generator.common.ConfigurationPreview
import com.niefigger.hub.ui.generator.common.GeneratorActions
import com.niefigger.hub.ui.generator.common.PaddingHeaderEditor
import com.niefigger.hub.ui.generator.common.NetworkEditor
import com.niefigger.hub.ui.generator.common.GeneratorNumberField
import com.niefigger.hub.ui.generator.common.AwgAdvancedEditor
import com.niefigger.hub.ui.generator.common.WireSockMaskingEditor
import com.niefigger.hub.ui.generator.common.SignatureEditor
import com.niefigger.hub.ui.generator.common.JunkPacketEditor
import com.niefigger.hub.ui.generator.common.GeneratorCard
import com.niefigger.hub.ui.generator.common.GeneratorChoice
import com.niefigger.hub.ui.generator.common.GeneratorExpandable
import com.niefigger.hub.ui.generator.common.GeneratorHeader
import com.niefigger.hub.ui.generator.common.GeneratorSectionTile
import com.niefigger.hub.ui.generator.common.GeneratorToggle
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf

@Composable
internal fun ProtonScreen(
    presets: ProtonPresets,
    state: ProtonScreenState,
    onPick: () -> Unit,
    onCopy: (String) -> Unit,
    onSave: (List<Conf.Output>) -> Unit,
    onImport: (String) -> Unit,
    onShare: (String) -> Unit,
    externalEditActions: Boolean = false,
    onPickCatalog: () -> Unit = {},
    scope: CoroutineScope,
    onOpenLogs: () -> Unit
) {
    var paste by remember { mutableStateOf(false) }
    var domainDialog by remember { mutableStateOf(false) }
    // Shared operation state drives both editor and platform action panel.
    val busy = state.busy
    val s = state.options
    val sources = state.sources
    val advanced = state.advanced
    fun change(next: Conf.Options) = state.change(next)
    val batch = state.result
    val reset = state::requestReset
    if (batch != null && batch.outputs.isNotEmpty()) {
        ProtonResults(batch, s.format, state.nativeTransport != null, state.overMasque, state.probeResult, state.selectedAwg, onCopy, onSave, onImport, onShare, state::editConfiguration, reset, onOpenLogs, true)
    } else {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorHeader(stringResource(R.string.generator_protonvpn_converter), stringResource(R.string.generator_convert_proton_wireguard_configurations), Icons.Filled.Security)
        OutlinedButton(onClick = onOpenLogs) { Text(stringResource(R.string.generator_tool_view_logs)) }
        GeneratorCard(stringResource(R.string.generator_source_configuration), Icons.Filled.FolderOpen) {
            GeneratorActions {
                FilledTonalButton(onClick = onPick, enabled = !busy) { Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.generator_select_files)) }
                OutlinedButton(onClick = { paste = true }, enabled = !busy) { Icon(Icons.Filled.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.generator_paste_text)) }
            }
            if (sources.isEmpty()) Text(stringResource(R.string.generator_no_configuration_files_selected), style = MaterialTheme.typography.bodySmall)
            sources.forEachIndexed { index, source ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(source.name, Modifier.weight(1f))
                    TextButton(onClick = { state.updateSources(sources.filterIndexed { i, _ -> i != index }) }, enabled = !busy) { Text(stringResource(R.string.generator_remove)) }
                }
            }
        }
        GeneratorCard(stringResource(R.string.generator_native_proton), Icons.Filled.Dns) {
            GeneratorToggle(stringResource(R.string.generator_native_proton_enable), state.nativeTransport != null, !busy) {
                state.selectNativeTransport(if (it) ProtonEndpointCatalog.Transport.UDP else null)
            }
            if (state.nativeTransport != null) {
                FilledTonalButton(onClick = onPickCatalog, enabled = !busy) {
                    Text(stringResource(R.string.generator_proton_catalog_pick))
                }
                Text(stringResource(R.string.generator_proton_catalog_count, state.catalog.size), style = MaterialTheme.typography.bodySmall)
                if (state.catalog.isNotEmpty()) TextButton(onClick = state::clearCatalog, enabled = !busy) {
                    Text(stringResource(R.string.generator_remove))
                }
                GeneratorChoice(stringResource(R.string.generator_proton_transport), ProtonEndpointCatalog.Transport.values().toList(),
                    state.nativeTransport ?: ProtonEndpointCatalog.Transport.UDP, !busy, state::selectNativeTransport, Icons.Filled.Dns) {
                    when (it) {
                        ProtonEndpointCatalog.Transport.UDP -> "WireGuard UDP"
                        ProtonEndpointCatalog.Transport.TCP -> "Proton TCP"
                        ProtonEndpointCatalog.Transport.TCP_BYEDPI -> "Proton TCP + ByeDPI (S14 Preview)"
                        ProtonEndpointCatalog.Transport.STEALTH -> "Proton Stealth"
                    }
                }
                if (state.nativeTransport == ProtonEndpointCatalog.Transport.TCP_BYEDPI) {
                    GeneratorChoice(stringResource(R.string.s14_tcp_strategy), listOf("baseline", "split", "split_multi", "adaptive"),
                        state.tcpStrategy, !busy, state::changeTcpStrategy, Icons.Filled.Dns) { it }
                }
                if (state.nativeTransport == ProtonEndpointCatalog.Transport.UDP) {
                    GeneratorToggle(stringResource(R.string.generator_proton_masque_mode), state.overMasque, !busy, state::selectOverMasque)
                    if (state.overMasque) {
                        Text(stringResource(R.string.generator_proton_masque_hint), style = MaterialTheme.typography.bodySmall)
                        if (state.canUseAwg) GeneratorToggle(stringResource(R.string.generator_proton_warp_awg), state.warpAwg, !busy, state::selectWarpAwg)
                        if (state.warpAwg) {
                            Text(stringResource(R.string.generator_proton_warp_awg_hint), style = MaterialTheme.typography.bodySmall)
                            state.awgAttempt?.let { (index, total) -> Text(stringResource(R.string.generator_proton_awg_attempt, index, total)) }
                        }
                        Text(stringResource(if (!state.verifyChain) R.string.generator_tool_unverified
                            else if (state.warpAwg && state.autoSelectAwg) when (state.awgSelectionMode) {
                                ProtonAwgSelection.Mode.ADAPTIVE -> R.string.generator_tool_adaptive
                                ProtonAwgSelection.Mode.FIRST_VERIFIED -> R.string.generator_tool_first
                                ProtonAwgSelection.Mode.LOWEST_LATENCY -> R.string.generator_tool_full
                            } else R.string.generator_proton_verify_chain),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.verifyChain) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                        if (!state.warpAwg) GeneratorChoice(stringResource(R.string.generator_masque_http), MasqueExporter.Http.entries, state.masqueHttp,
                            !busy, state::changeMasqueHttp, Icons.Filled.Dns) { http -> when (http) {
                                MasqueExporter.Http.H2 -> "HTTP/2 (TCP)"
                                MasqueExporter.Http.H3 -> "HTTP/3 (QUIC)"
                                MasqueExporter.Http.AUTO -> stringResource(R.string.generator_masque_auto)
                            } }
                    }
                }
                if (state.manualTcpMode) {
                    FilledTonalButton(onClick = { state.findTcpEndpoint(scope) }, enabled = state.canLookupTcp) {
                        Text(stringResource(R.string.s14_lookup_lookup))
                    }
                    state.tcpLookupResult?.let { lookup ->
                        val message = when (lookup.status) {
                            ProtonTcpEndpointLookup.Status.FOUND -> stringResource(R.string.s14_lookup_found)
                            ProtonTcpEndpointLookup.Status.PORTS_UNAVAILABLE -> stringResource(R.string.s14_lookup_missing_ports)
                            ProtonTcpEndpointLookup.Status.NO_MATCH -> stringResource(R.string.s14_lookup_no_match)
                            ProtonTcpEndpointLookup.Status.AMBIGUOUS -> stringResource(R.string.s14_lookup_ambiguous)
                            ProtonTcpEndpointLookup.Status.OFFLINE -> stringResource(R.string.s14_lookup_offline)
                            ProtonTcpEndpointLookup.Status.INVALID -> stringResource(R.string.s14_lookup_invalid)
                            ProtonTcpEndpointLookup.Status.ACCESS_DENIED -> stringResource(R.string.s14_lookup_denied)
                            ProtonTcpEndpointLookup.Status.GUEST_REJECTED_2064 -> stringResource(R.string.s14_lookup_guest_2064)
                            ProtonTcpEndpointLookup.Status.UNAVAILABLE -> stringResource(R.string.s14_lookup_unavailable)
                        }
                        Text(message, style = MaterialTheme.typography.bodySmall)
                        if (lookup.status != ProtonTcpEndpointLookup.Status.FOUND && lookup.trace.isNotEmpty()) {
                            lookup.trace.lastOrNull { it.kind != ProtonTcpEndpointLookup.Kind.OK }?.let {
                                Text(it.line(), style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = onOpenLogs) { Text(stringResource(R.string.generator_tool_view_logs)) }
                        }
                        if (lookup.cached) Text(stringResource(R.string.s14_lookup_cache), style = MaterialTheme.typography.bodySmall)
                        if (lookup.ports.isNotEmpty()) {
                            Text(stringResource(R.string.s14_lookup_ports, lookup.ports.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
                        }
                        if (lookup.host != null) TextButton(onClick = state::useManualTcpEndpoint, enabled = !busy) {
                            Text(stringResource(R.string.s14_lookup_manual))
                        }
                    }
                    OutlinedTextField(state.nativeHost, state::changeNativeHost, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.s14_tcp_ip)) })
                    OutlinedTextField(state.nativePort, state::changeNativePort, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.s14_tcp_port)) })
                    Text(stringResource(R.string.s14_tcp_manual_hint), style = MaterialTheme.typography.bodySmall)
                    if (!state.manualTcpEndpointValid || sources.size != 1) {
                        Text(stringResource(R.string.s14_tcp_manual_error), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    OutlinedTextField(state.nativePort, state::changeNativePort, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text(stringResource(if (state.overMasque && state.catalog.isEmpty()) R.string.generator_proton_chain_port else R.string.generator_proton_manual_port)) })
                    Text(stringResource(if (state.overMasque) R.string.generator_proton_chain_catalog_hint else R.string.generator_proton_native_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (state.nativeTransport == null) {
        GeneratorChoice(stringResource(R.string.generator_config_format), Conf.Format.entries, s.format, !busy, { change(presets.selectFormat(s, it)) }, Icons.Filled.Description) {
                when (it) {
                    Conf.Format.AWG -> "AmneziaWG (.conf)"
                    Conf.Format.WIRESOCK -> "WireSock (.conf)"
                    Conf.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    Conf.Format.XRAY -> "Xray (.json)"
                }
            }
        GeneratorChoice(stringResource(R.string.generator_endpoint), listOf<Int?>(null) + Conf.ports, s.port, !busy, { change(s.copy(port = it)) }, Icons.Filled.Dns) {
            it?.let { port -> stringResource(R.string.generator_port, port) } ?: stringResource(R.string.generator_original_port)
        }
        if (state.canRestoreResult) {
            Text(stringResource(R.string.generator_proton_restore_hint), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = state::restoreResult, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.generator_proton_restore))
            }
        }
        GeneratorSectionTile(stringResource(R.string.generator_advanced_settings), if (advanced) stringResource(R.string.generator_hide_advanced_settings) else stringResource(R.string.generator_show_advanced_settings), Icons.Filled.Tune, !busy, advanced) { state.advanced = !advanced }
        GeneratorExpandable(advanced) {
            val defaultJunk = if (s.format == Conf.Format.XRAY) Conf.Junk.CUSTOM else Conf.Junk.LIGHT
            val effectiveJunk = when (s.junk) {
                Conf.Junk.LIGHT -> listOf(3, 1, 3)
                Conf.Junk.HEAVY -> listOf(30, 10, 30)
                Conf.Junk.CUSTOM -> listOf(s.jc, s.jmin, s.jmax)
            }
            JunkPacketEditor(s.noJunk, !busy,
                onToggle = { change(s.copy(noJunk = it)) },
                onRandomize = { change(presets.randomJunk(s)) },
                onReset = {
                    change(if (defaultJunk == Conf.Junk.CUSTOM)
                        s.copy(junk = defaultJunk, jc = 5, jmin = 40, jmax = 70)
                    else s.copy(junk = defaultJunk, jc = 128, jmin = 1279, jmax = 1280))
                },
                preset = {
                    GeneratorChoice(stringResource(R.string.generator_preset), Conf.Junk.entries, s.junk, !busy, { change(s.copy(junk = it)) }, Icons.Filled.Description) {
                        when (it) { Conf.Junk.LIGHT -> "Jc 3 · 1–3"; Conf.Junk.HEAVY -> "Jc 30 · 10–30"; Conf.Junk.CUSTOM -> stringResource(R.string.generator_custom) }
                    }
                }) { label ->
                    val index = listOf("Jc", "Jmin", "Jmax").indexOf(label)
                    GeneratorNumberField(label, effectiveJunk[index], !busy && s.junk == Conf.Junk.CUSTOM) { value ->
                        change(when (index) {
                            0 -> s.copy(jc = value)
                            1 -> s.copy(jmin = value)
                            else -> s.copy(jmax = value)
                        })
                    }
                }
            if (!s.noJunk && s.format != Conf.Format.XRAY) {
                PaddingHeaderEditor(s.paddingHeaders, !busy, preserveSource = true) {
                    change(s.copy(paddingHeaders = it))
                }
            }
            if (s.format == Conf.Format.WIRESOCK) {
                WireSockMaskingEditor(s.wsDomain, s.wsIp, s.wsBrowser, !busy,
                    listOf("quic", "dns"), listOf("chrome", "firefox", "curl"),
                    { change(s.copy(wsDomain = it)) }, { change(s.copy(wsIp = it)) },
                    { change(s.copy(wsBrowser = it)) }) {
                        TextButton(onClick = { change(presets.randomWireSock(s)) }, enabled = !busy) { Text(stringResource(R.string.generator_random_domain)) }
                    }
            } else {
                SignatureEditor(s.i, s.format == Conf.Format.XRAY, !busy,
                    stringResource(R.string.generator_empty_fields_preserve_the_source_if_i1),
                    { change(s.copy(i = it)) }) {
                        TextButton(onClick = { change(presets.randomI1(s)) }, enabled = !busy) { Text(stringResource(R.string.generator_randomize)) }
                        TextButton(onClick = { domainDialog = true }, enabled = !busy) { Text(stringResource(R.string.generator_from_domain)) }
                    }
            }
            if (s.format != Conf.Format.XRAY) {
                AwgAdvancedEditor(s.awg3, s.ranges, !busy,
                    { change(s.copy(awg3 = it)) }, { change(s.copy(ranges = it)) },
                    onRandomize = { change(presets.randomAwg3(s)) },
                    note = if (s.format == Conf.Format.WIRESOCK) stringResource(R.string.generator_awg_3_x_options_require_a_compatible) else null) {
                        GeneratorToggle(stringResource(R.string.generator_awg_3_1_disable_cookies), s.awg31, !busy) { change(s.copy(awg31 = it)) }
                    }
            }
            NetworkEditor(s.mtu, s.keepalive, !busy, preserveSource = true,
                onMtu = { change(s.copy(mtu = it)) },
                onKeepalive = { change(s.copy(keepalive = it)) })
            if (s.format == Conf.Format.AWG || s.format == Conf.Format.WIRESOCK) {
                GeneratorCard(stringResource(R.string.generator_split_tunneling)) {
                    GeneratorToggle(stringResource(R.string.generator_exclude_lan), s.excludeLan, !busy) { change(presets.excludeLan(s, it)) }
                }
            }
        }
        }
        if (!externalEditActions) {
            if (busy) {
                OutlinedButton(onClick = state::cancelWork, enabled = !state.resetRequested,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(stringResource(R.string.generator_cancel)) }
            } else {
                Button(enabled = state.canConvert, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    onClick = { state.convert(scope) }) {
                    Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.generator_convert_configuration))
                }
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Info, null)
                Text(stringResource(R.string.generator_select_or_paste_proton_wireguard_files_and), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!externalEditActions) {
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (state.importing) stringResource(R.string.generator_importing_configurations) else stringResource(R.string.generator_working))
            }
            state.error?.let { error ->
                val message = if (error == "I1 generation failed") stringResource(R.string.generator_i1_failed) else error
                Text(message, color = MaterialTheme.colorScheme.error)
            }
            batch?.errors?.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(enabled = state.canReset, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = reset) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.generator_reset_configuration)) }
        }
    }
    }
    if (paste) ProtonTextDialog(stringResource(R.string.generator_paste_configuration), stringResource(R.string.generator_wireguard_configuration), true, { paste = false }) { value ->
        try {
            state.updateSources(ProtonImport.append(sources, ProtonParser.Source("pasted_${sources.size + 1}.conf", value)))
        } catch (e: IllegalArgumentException) {
            state.fail(state.revision, e.message ?: "Import failed")
        }
        paste = false
    }
    if (domainDialog) ProtonTextDialog(stringResource(R.string.generator_generate_quic_i1), stringResource(R.string.generator_domain), false, { domainDialog = false }) { value ->
        domainDialog = false
        state.generateDomain(scope, presets, value)
    }
    if (state.resetRequested) {
        AlertDialog(onDismissRequest = state::dismissReset,
            title = { Text(stringResource(R.string.generator_reset_configuration_056)) },
            text = { Text(stringResource(R.string.generator_imported_configurations_and_conversion_results_will_be)) },
            confirmButton = {
                TextButton(onClick = state::confirmReset,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.generator_reset_configuration))
                }
            },
            dismissButton = { TextButton(onClick = state::dismissReset) { Text(stringResource(R.string.generator_cancel)) } })
    }
}

@Composable
private fun ProtonResults(
    batch: ProtonStructuredExporter.Batch,
    format: Conf.Format,
    native: Boolean,
    overMasque: Boolean,
    probeResult: ProtonMasqueChain.ProbeResult?,
    selectedAwg: ProtonAwgSelection.Candidate?,
    onCopy: (String) -> Unit,
    onSave: (List<Conf.Output>) -> Unit,
    onImport: (String) -> Unit,
    onShare: (String) -> Unit,
    editConfiguration: () -> Unit,
    reset: () -> Unit,
    openDiagnostics: () -> Unit,
    hasDiagnostics: Boolean
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header") { GeneratorHeader(stringResource(R.string.generator_protonvpn_converter), stringResource(R.string.generator_convert_proton_wireguard_configurations), Icons.Filled.Security) }
        items(batch.errors.size, key = { "error-$it" }) { index ->
            Text(batch.errors[index], color = MaterialTheme.colorScheme.error)
        }
        item(key = "summary") {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, Modifier.size(30.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.generator_configuration_generated), style = MaterialTheme.typography.titleMedium)
                        Text(if (overMasque && probeResult != null) stringResource(R.string.generator_proton_verified_chain) else if (overMasque) stringResource(R.string.generator_proton_masque_unverified) else if (batch.errors.isEmpty()) stringResource(R.string.generator_ready_to_use) else stringResource(R.string.generator_some_files_failed))
                        if (probeResult != null) Text(stringResource(R.string.generator_proton_probe_latency, probeResult.outerMs, probeResult.endToEndMs))
                        if (selectedAwg != null) Text(stringResource(R.string.generator_proton_awg_selected, selectedAwg.endpoint, selectedAwg.strategyLabel))
                    }
                }
            }
        }
        if (hasDiagnostics) item(key = "diagnostics") { OutlinedButton(onClick = openDiagnostics) { Text(stringResource(R.string.generator_warp_tab_logs)) } }
        item(key = "actions") {
            GeneratorCard(stringResource(R.string.generator_count, batch.outputs.size)) {
                if (batch.outputs.size > 1) {
                    GeneratorActions {
                        TextButton(onClick = { onCopy(batch.outputs.joinToString("\n") { "### ${it.fileName}\n${it.text}" }) }) { Text(stringResource(R.string.generator_copy_all)) }
                        TextButton(onClick = { onSave(batch.outputs) }) { Text(stringResource(R.string.generator_save_all)) }
                    }
                }
            }
        }
        items(batch.outputs, key = { "output:${it.fileName}" }) { output ->
            GeneratorCard(output.fileName) {
                if (native && !overMasque) Text(stringResource(R.string.generator_proton_import_dns_notice), style = MaterialTheme.typography.bodySmall)
                if (overMasque) {
                    var reveal by remember(output) { mutableStateOf(false) }
                    GeneratorToggle(stringResource(R.string.generator_warp_show_key), reveal, true) { reveal = it }
                    Text(stringResource(R.string.generator_proton_masque_secret), style = MaterialTheme.typography.bodySmall)
                    ConfigurationPreview(if (reveal) output.text else redactChainKeys(output.text))
                } else ConfigurationPreview(output.text)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.generator_copy)) }
                    FilledTonalButton(onClick = { onSave(listOf(output)) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.generator_save)) }
                    FilledTonalButton(onClick = { onShare(output.text) }) { Text(stringResource(R.string.generator_share)) }
                    if (native || format == Conf.Format.AWG || format == Conf.Format.WIRESOCK) {
                        FilledTonalButton(onClick = { onImport(output.text) }) {
                            Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(if (overMasque) R.string.generator_proton_import_chain else if (native) R.string.generator_proton_import_endpoint else R.string.generator_import))
                        }
                    }
                }
            }
        }
        item(key = "edit") {
            OutlinedButton(onClick = editConfiguration, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.generator_edit_configuration))
            }
        }
        item(key = "reset") {
            OutlinedButton(onClick = reset, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.generator_reset_configuration))
            }
        }
    }
}

@Composable private fun ProtonTextDialog(title: String, label: String, multiline: Boolean, dismiss: () -> Unit, submit: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 5 else 1, maxLines = if (multiline) 10 else 1)
    }, confirmButton = { TextButton(onClick = { submit(value.trim()) }, enabled = value.isNotBlank()) { Text(stringResource(R.string.generator_confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.generator_cancel)) } })
}

private fun redactChainKeys(text: String): String = try {
    fun redact(node: Any?) {
        when (node) {
            is org.json.JSONObject -> node.keys().asSequence().toList().forEach { key ->
                if (key in setOf("private_key", "pre_shared_key")) node.put(key, "<hidden>") else redact(node.opt(key))
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) redact(node.opt(i))
        }
    }
    org.json.JSONObject(text).also(::redact).toString(2)
} catch (_: Exception) { "<hidden>" }
