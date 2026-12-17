package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation
import com.niefigger.hub.config.wireguard.WarpConfExporter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import com.niefigger.hub.ui.generator.common.ConfigurationPreview
import com.niefigger.hub.ui.generator.common.GeneratorActions
import com.niefigger.hub.ui.generator.common.PaddingHeaderEditor
import com.niefigger.hub.ui.generator.common.GeneratorNumberField
import com.niefigger.hub.ui.generator.common.NetworkEditor
import com.niefigger.hub.ui.generator.common.AwgAdvancedEditor
import com.niefigger.hub.ui.generator.common.WireSockMaskingEditor
import com.niefigger.hub.ui.generator.common.SignatureEditor
import com.niefigger.hub.ui.generator.common.JunkPacketEditor
import com.niefigger.hub.ui.generator.common.GeneratorCard
import com.niefigger.hub.ui.generator.common.GeneratorChoice
import com.niefigger.hub.ui.generator.common.GeneratorExpandable
import com.niefigger.hub.ui.generator.common.GeneratorField
import com.niefigger.hub.ui.generator.common.GeneratorHeader
import com.niefigger.hub.ui.generator.common.GeneratorSectionTile
import com.niefigger.hub.ui.generator.common.GeneratorTile
import com.niefigger.hub.ui.generator.common.GeneratorToggle
import kotlin.random.Random
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.Settings
import kotlinx.coroutines.launch

@Composable
internal fun WarpScreen(model: WarpViewModel, onCopy: (String) -> Unit,
                        onSave: (WarpConfExporter.Output) -> Unit,
                        onImport: (String) -> Unit,
                        onShare: (String) -> Unit,
                        externalEditActions: Boolean = false,
                        dpiSettings: (@Composable (() -> Unit) -> Unit)? = null) {
    val state by model.state.collectAsState()
    val logs by model.logs.collectAsState()
    var logsOpen by rememberSaveable { mutableStateOf(false) }
    val s = state.settings
    val enabled = !state.busy
    val useExternalActions = externalEditActions && state.canShowEditActions
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Keep expansion state outside the conditional editor so it survives
    // transitions between generated output and settings.
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(scrollState).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorHeader(stringResource(R.string.generator_warp_generator), stringResource(R.string.generator_generate_a_cloudflare_warp_configuration), Icons.Filled.Cloud)
        TabRow(selectedTabIndex = if (logsOpen) 1 else 0) {
            Tab(selected = !logsOpen, onClick = { logsOpen = false }, text = { Text(stringResource(R.string.generator_warp_tab_config)) })
            Tab(selected = logsOpen, onClick = { logsOpen = true }, text = { Text(stringResource(R.string.generator_warp_tab_logs)) })
        }
        if (logsOpen) {
            Text(stringResource(R.string.generator_warp_logs_hint), style = MaterialTheme.typography.bodySmall)
            GeneratorActions {
                TextButton(enabled = logs.isNotEmpty(), onClick = { onCopy(model.logsText()) }) { Text(stringResource(R.string.generator_copy)) }
                TextButton(enabled = logs.isNotEmpty() && !state.busy, onClick = model::clearLogs) { Text(stringResource(R.string.generator_warp_logs_clear)) }
            }
            if (logs.isEmpty()) Text(stringResource(R.string.generator_warp_logs_empty))
            else SelectionContainer { Text(logs.joinToString("\n"), style = MaterialTheme.typography.bodySmall) }
        } else {
        if (state.accountAddress != null) {
            Text(stringResource(R.string.generator_using_the_existing_warp_account_no_new),
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.output == null || state.busy) {
        GeneratorChoice(stringResource(R.string.generator_warp_protocol), WarpViewModel.Protocol.entries, state.protocol,
            enabled && !state.resetRequested, model::protocol, Icons.Filled.Cloud) {
            if (it == WarpViewModel.Protocol.MASQUE) "MASQUE" else "WireGuard / AmneziaWG"
        }
        if (dpiSettings != null && state.protocol == WarpViewModel.Protocol.WIREGUARD) {
            var dpiOpen by remember { mutableStateOf(false) }
            if (dpiOpen) dpiSettings { dpiOpen = false }
            TextButton(onClick = { dpiOpen = true }, enabled = enabled && !state.resetRequested) {
                Text(stringResource(R.string.generator_byedpi_settings))
            }
        }
        if (model.canRememberAccount) {
            GeneratorToggle(stringResource(R.string.generator_warp_remember), state.rememberAccount, enabled && !state.resetRequested, model::rememberAccount)
            Text(stringResource(R.string.generator_warp_remember_hint), style = MaterialTheme.typography.bodySmall)
        }
        state.strategyProgress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (state.protocol == WarpViewModel.Protocol.MASQUE) {
            val ms = state.masqueSettings
            GeneratorChoice(stringResource(R.string.generator_config_format), MasqueExporter.availableFormats, ms.format, enabled, { format ->
                val http = if (ms.http in MasqueExporter.allowedHttp(format)) ms.http else MasqueExporter.Http.H3
                model.masqueSettings(ms.copy(format = format, http = http))
            }, Icons.Filled.Description) { format -> when (format) {
                MasqueExporter.Format.NF_CORE -> "NF Core (.json)"
                MasqueExporter.Format.MIHOMO -> "Mihomo (.yaml)"
                MasqueExporter.Format.XRAY -> "Xray (.json)"
            } }
            GeneratorChoice(stringResource(R.string.generator_masque_http), MasqueExporter.allowedHttp(ms.format), ms.http, enabled,
                { model.masqueSettings(ms.copy(http = it)) }, Icons.Filled.Dns) { http -> when (http) {
                MasqueExporter.Http.H3 -> "HTTP/3 (QUIC)"
                MasqueExporter.Http.H2 -> "HTTP/2 (TCP)"
                MasqueExporter.Http.AUTO -> stringResource(R.string.generator_masque_auto)
            } }
            GeneratorField(stringResource(R.string.generator_masque_sni), ms.sni, enabled) { model.masqueSettings(ms.copy(sni = it)) }
            Text(stringResource(R.string.generator_masque_sni_hint), style = MaterialTheme.typography.bodySmall)
            if (ms.format == MasqueExporter.Format.NF_CORE) {
                if (ms.http != MasqueExporter.Http.H3) {
                    GeneratorField(stringResource(R.string.generator_masque_h2_endpoint), ms.http2Address, enabled) { model.masqueSettings(ms.copy(http2Address = it)) }
                    GeneratorField(stringResource(R.string.generator_masque_h2_port), ms.http2Port, enabled) { model.masqueSettings(ms.copy(http2Port = it)) }
                }
                Text(stringResource(R.string.generator_masque_live_hint), style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(R.string.generator_warp_private_hint), style = MaterialTheme.typography.bodySmall)
        } else {
        GeneratorChoice(stringResource(R.string.generator_config_format), WarpGenerator.Format.entries, s.format, enabled,
                { model.settings(s.copy(format = it)) }, Icons.Filled.Description, { format -> when (format) {
                    WarpGenerator.Format.AWG -> "AmneziaWG (.conf)"
                    WarpGenerator.Format.WIRESOCK -> "WireSock (.conf)"
                    WarpGenerator.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    WarpGenerator.Format.XRAY -> "Xray (.json)"
                } })
        GeneratorChoice(stringResource(R.string.generator_endpoint), WarpPresets.EndpointMode.entries, s.endpointMode, enabled,
                { model.settings(s.copy(endpointMode = it)) }, Icons.Filled.Dns)
            if (s.endpointMode == WarpPresets.EndpointMode.CUSTOM)
                GeneratorField(stringResource(R.string.generator_custom_endpoint), s.customEndpoint, enabled) { model.settings(s.copy(customEndpoint = it)) }
        GeneratorSectionTile(stringResource(R.string.generator_advanced_settings), if (advancedExpanded) stringResource(R.string.generator_hide_advanced_settings) else stringResource(R.string.generator_show_advanced_settings), Icons.Filled.Tune, enabled, advancedExpanded) { advancedExpanded = !advancedExpanded }
        GeneratorExpandable(advancedExpanded) {
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.XRAY) {
            GeneratorCard(stringResource(R.string.generator_configuration_options)) {
                if (s.format == WarpGenerator.Format.AWG)
                    GeneratorChoice(stringResource(R.string.generator_variant), WarpConfExporter.Variant.entries, s.variant, enabled,
                        { model.settings(s.copy(variant = it)) })
                if (s.format == WarpGenerator.Format.XRAY || s.variant == WarpConfExporter.Variant.DOMAIN)
                    GeneratorField(stringResource(R.string.generator_domain), s.domain, enabled) { model.settings(s.copy(domain = it)) }
            }
        }
        val defaults = WarpConfigValidation.junk(emptyMap(), xray = s.format == WarpGenerator.Format.XRAY)
        JunkPacketEditor(s.noJunk, enabled,
            onToggle = { model.settings(s.copy(noJunk = it)) },
            onRandomize = {
                val min = Random.nextInt(1, 201)
                model.settings(s.copy(junkOverrides = mapOf(
                    "jc" to Random.nextInt(1, 101).toString(),
                    "jmin" to min.toString(), "jmax" to Random.nextInt(min + 1, 202).toString())))
            },
            onReset = { model.settings(s.copy(junkOverrides = emptyMap())) },
            preset = {
                val custom = s.junkOverrides.isNotEmpty()
                GeneratorChoice(stringResource(R.string.generator_preset), listOf(false, true), custom, enabled, {
                    model.settings(s.copy(junkOverrides = if (it) defaults else emptyMap()))
                }, Icons.Filled.Description) {
                    if (it) stringResource(R.string.generator_custom) else "Jc ${defaults.getValue("jc")} · ${defaults.getValue("jmin")}–${defaults.getValue("jmax")}"
                }
            }) { label ->
                val key = label.lowercase(java.util.Locale.ROOT)
                GeneratorNumberField(label, s.junkOverrides[key]?.toIntOrNull() ?: defaults.getValue(key).toInt(),
                    enabled && s.junkOverrides.isNotEmpty()) {
                    model.settings(s.copy(junkOverrides = s.junkOverrides + (key to it.toString())))
                }
            }
        if (!s.noJunk && s.format != WarpGenerator.Format.XRAY) {
            PaddingHeaderEditor(s.paddingHeaders, enabled, preserveSource = false) {
                model.settings(s.copy(paddingHeaders = it))
            }
        }
        if (s.format == WarpGenerator.Format.WIRESOCK) {
            WireSockMaskingEditor(s.domain, s.wireSockIp, s.wireSockIb, enabled,
                listOf("QUIC", "DNS"), listOf("Chrome", "Firefox", "cURL"),
                { model.settings(s.copy(domain = it)) }, { model.settings(s.copy(wireSockIp = it)) },
                { model.settings(s.copy(wireSockIb = it)) })
        } else {
            SignatureEditor(s.i, s.format == WarpGenerator.Format.XRAY, enabled,
                stringResource(R.string.generator_empty_fields_use_the_selected_variant_or),
                { model.settings(s.copy(i = it)) })
        }
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.CLASH) {
            AwgAdvancedEditor(s.awg3Enabled, s.awg3, enabled,
                { model.settings(s.copy(awg3Enabled = it)) }, { model.settings(s.copy(awg3 = it)) },
                onRandomize = {
                    fun range(a: Int, b: Int, c: Int, d: Int) = "${Random.nextInt(a, b + 1)}-${Random.nextInt(c, d + 1)}"
                    model.settings(s.copy(awg3 = mapOf(
                        "ContentPaddingAddition" to range(5,49,50,110),
                        "MaxHandshakeAttempts" to range(5,24,25,40),
                        "KeepaliveTimeout" to range(5,10,11,25),
                        "RejectAfterTime" to range(50,99,100,200),
                        "RekeyAfterTime" to range(50,99,100,150),
                        "RekeyTimeout" to range(3,9,10,15))))
                }) {
                    GeneratorToggle("AWG 3.1", s.awg31Enabled, enabled) { model.settings(s.copy(awg31Enabled = it)) }
                    if (s.awg31Enabled) {
                        GeneratorToggle(stringResource(R.string.generator_random_trailers), s.randomTrailers, enabled) { model.settings(s.copy(randomTrailers = it)) }
                        Text(stringResource(R.string.generator_requires_matching_server_support_leave_off_for),
                            style = MaterialTheme.typography.bodySmall)
                        GeneratorToggle(stringResource(R.string.generator_disable_cookies), s.disableCookies, enabled) { model.settings(s.copy(disableCookies = it)) }
                        Text(stringResource(R.string.generator_disables_local_handshake_flood_protection), style = MaterialTheme.typography.bodySmall)
                    }
                }
        }
        NetworkEditor(s.mtu, s.keepalive, enabled, preserveSource = false,
            onMtu = { it?.let { n -> model.settings(s.copy(mtu = n)) } },
            onKeepalive = { model.settings(s.copy(keepalive = it)) },
            beforeMtu = {
                GeneratorChoice("DNS", model.presets.dns.map { it.id }, s.dnsId, enabled,
                    { model.settings(s.copy(dnsId = it)) },
                    display = { id -> model.presets.dns.first { it.id == id }.label })
            },
            beforeKeepalive = {
                GeneratorToggle("IPv6", s.ipv6, enabled) { model.settings(s.copy(ipv6 = it)) }
            })
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK) {
            var expanded by remember { mutableStateOf(false) }
            GeneratorCard(stringResource(R.string.generator_split_tunneling)) {
                GeneratorToggle(stringResource(R.string.generator_exclude_lan), s.excludeLan, enabled) {
                    model.settings(s.copy(excludeLan = it, sites = if (it) emptySet() else s.sites))
                }
                TextButton(onClick = { expanded = !expanded }) { Text(stringResource(R.string.generator_services, s.sites.size)) }
                if (expanded) model.presets.siteNames.forEach { (id, name) ->
                    GeneratorToggle(name, id in s.sites, enabled && !s.excludeLan) {
                        model.settings(s.copy(sites = if (it) s.sites + id else s.sites - id))
                    }
                }
            }
        }
        }
        }
        if (state.busy) {
            if (!useExternalActions) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = model::cancel) { Text(stringResource(R.string.generator_cancel)) }
            }
        } else if (!useExternalActions) Button(onClick = model::generate, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Filled.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (state.accountAddress == null) stringResource(R.string.generator_generate_configuration) else stringResource(R.string.generator_apply_configuration))
        }
        }
        if (!useExternalActions) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.output?.let { output ->
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null); Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text(stringResource(R.string.generator_configuration_generated), style = MaterialTheme.typography.titleMedium); Text(stringResource(R.string.generator_ready_to_use)) }
                }
            }
            GeneratorCard(stringResource(R.string.generator_configuration)) {
                Text(output.fileName)
                var revealKey by remember(output) { mutableStateOf(false) }
                GeneratorToggle(stringResource(R.string.generator_warp_show_key), revealKey, true) { revealKey = it }
                ConfigurationPreview(output.previewText(revealKey))
                Text(stringResource(R.string.generator_warp_private_hint), style = MaterialTheme.typography.bodySmall)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.generator_copy)) }
                    FilledTonalButton(onClick = { onSave(output) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.generator_save)) }
                    FilledTonalButton(onClick = { onShare(output.text) }) { Text(stringResource(R.string.generator_share)) }
                    if ((state.protocol == WarpViewModel.Protocol.WIREGUARD &&
                        (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK)) ||
                        (state.protocol == WarpViewModel.Protocol.MASQUE && state.masqueSettings.format == MasqueExporter.Format.NF_CORE)) {
                        FilledTonalButton(onClick = { onImport(output.text) }) {
                            Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.generator_import))
                        }
                    }
                }
            }
            OutlinedButton(onClick = {
                advancedExpanded = true
                model.editConfiguration()
                scope.launch { scrollState.animateScrollTo(0) }
            }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.generator_edit_configuration))
            }
            OutlinedButton(onClick = model::regenerate, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.generator_regenerate_configuration))
            }
        }
        if ((state.accountAddress != null || state.rememberAccount) && enabled && !useExternalActions) {
            OutlinedButton(onClick = model::requestResetAccount, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.generator_reset_account))
            }
        }
        }
    }
    if (state.resetRequested) {
        AlertDialog(
            onDismissRequest = model::dismissResetAccount,
            title = { Text(stringResource(R.string.generator_reset_account_089)) },
            text = { Text(stringResource(R.string.generator_the_current_warp_account_and_generated_configuration)) },
            confirmButton = {
                TextButton(onClick = model::confirmResetAccount,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.generator_reset_account))
                }
            },
            dismissButton = {
                TextButton(onClick = model::dismissResetAccount) { Text(stringResource(R.string.generator_cancel)) }
            }
        )
    }
}

@Composable
private fun WarpTransportChoice(value: WarpViewModel.Transport, enabled: Boolean, options: List<WarpViewModel.Transport>, change: (WarpViewModel.Transport) -> Unit, dpiSettings: (@Composable (() -> Unit) -> Unit)?) {
    var expanded by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) {
            expanded = false
            settings = false
        }
    }
    val byedpiLabel = stringResource(R.string.generator_byedpi_automatic)
    val proxyLabel = stringResource(R.string.generator_local_proxy)
    val directLabel = stringResource(R.string.generator_direct)
    val autoLabel = stringResource(R.string.generator_warp_auto)
    fun label(t: WarpViewModel.Transport) = when (t) {
        WarpViewModel.Transport.AUTO -> autoLabel
        WarpViewModel.Transport.DIRECT -> directLabel
        WarpViewModel.Transport.LOCAL_PROXY -> proxyLabel
        WarpViewModel.Transport.BYEDPI -> byedpiLabel
    }
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { GeneratorTile(stringResource(R.string.generator_api_connection), label(value), Icons.Filled.AccountTree, enabled, expanded) { expanded = true } }
            if (dpiSettings != null && (value == WarpViewModel.Transport.BYEDPI ||
                (value == WarpViewModel.Transport.AUTO && WarpViewModel.Transport.BYEDPI in options))) IconButton(onClick = { settings = true }, enabled = enabled) {
                Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.generator_byedpi_settings))
            }
        }
        DropdownMenu(expanded && enabled, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) },
                    onClick = { expanded = false; change(option) },
                    trailingIcon = if (option == WarpViewModel.Transport.BYEDPI) {
                        {
                            IconButton(onClick = { expanded = false; settings = true }) {
                                Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.generator_byedpi_settings))
                            }
                        }
                    } else null)
            }
        }
    }
    if (settings && enabled) dpiSettings?.invoke { settings = false }
}
