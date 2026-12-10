package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.WarpViewModel
import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.generator.warp.WarpConfigValidation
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
                        dpiSettings: (@Composable (() -> Unit) -> Unit)? = null,
                        externalEditActions: Boolean = false) {
    val state by model.state.collectAsState()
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
        GeneratorHeader("WARP Generator", "Generate a Cloudflare WARP configuration", Icons.Filled.Cloud)
        if (state.accountAddress != null) {
            Text("Using the existing WARP account. No new registration is needed.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.output == null || state.busy) {
        WarpTransportChoice(state.transport, enabled && state.accountAddress == null,
            model.availableTransports, model::transport, dpiSettings)
        state.strategyProgress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        GeneratorChoice("Config Format", WarpGenerator.Format.entries, s.format, enabled,
                { model.settings(s.copy(format = it)) }, Icons.Filled.Description, { format -> when (format) {
                    WarpGenerator.Format.AWG -> "AmneziaWG (.conf)"
                    WarpGenerator.Format.WIRESOCK -> "WireSock (.conf)"
                    WarpGenerator.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    WarpGenerator.Format.XRAY -> "Xray (.json)"
                } })
        GeneratorChoice("Endpoint", WarpPresets.EndpointMode.entries, s.endpointMode, enabled,
                { model.settings(s.copy(endpointMode = it)) }, Icons.Filled.Dns)
            if (s.endpointMode == WarpPresets.EndpointMode.CUSTOM)
                GeneratorField("Custom endpoint", s.customEndpoint, enabled) { model.settings(s.copy(customEndpoint = it)) }
        GeneratorSectionTile("Advanced settings", if (advancedExpanded) "Hide advanced settings" else "Show advanced settings", Icons.Filled.Tune, enabled, advancedExpanded) { advancedExpanded = !advancedExpanded }
        GeneratorExpandable(advancedExpanded) {
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.XRAY) {
            GeneratorCard("Configuration options") {
                if (s.format == WarpGenerator.Format.AWG)
                    GeneratorChoice("Variant", WarpConfExporter.Variant.entries, s.variant, enabled,
                        { model.settings(s.copy(variant = it)) })
                if (s.format == WarpGenerator.Format.XRAY || s.variant == WarpConfExporter.Variant.DOMAIN)
                    GeneratorField("Domain", s.domain, enabled) { model.settings(s.copy(domain = it)) }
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
                GeneratorChoice("Preset", listOf(false, true), custom, enabled, {
                    model.settings(s.copy(junkOverrides = if (it) defaults else emptyMap()))
                }, Icons.Filled.Description) {
                    if (it) "Custom" else "Jc ${defaults.getValue("jc")} · ${defaults.getValue("jmin")}–${defaults.getValue("jmax")}"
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
                "Empty fields use the selected variant or bundled packet.",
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
                        GeneratorToggle("Random trailers", s.randomTrailers, enabled) { model.settings(s.copy(randomTrailers = it)) }
                        Text("Requires matching server support. Leave off for standard WARP servers.",
                            style = MaterialTheme.typography.bodySmall)
                        GeneratorToggle("Disable cookies", s.disableCookies, enabled) { model.settings(s.copy(disableCookies = it)) }
                        Text("Disables local handshake flood protection.", style = MaterialTheme.typography.bodySmall)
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
            GeneratorCard("Split tunneling") {
                GeneratorToggle("Exclude LAN", s.excludeLan, enabled) {
                    model.settings(s.copy(excludeLan = it, sites = if (it) emptySet() else s.sites))
                }
                TextButton(onClick = { expanded = !expanded }) { Text("Select services (${s.sites.size})") }
                if (expanded) model.presets.siteNames.forEach { (id, name) ->
                    GeneratorToggle(name, id in s.sites, enabled && !s.excludeLan) {
                        model.settings(s.copy(sites = if (it) s.sites + id else s.sites - id))
                    }
                }
            }
        }
        }
        if (state.busy) {
            if (!useExternalActions) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = model::cancel) { Text("Cancel") }
            }
        } else if (!useExternalActions) Button(onClick = model::generate, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Filled.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (state.accountAddress == null) "Generate Configuration" else "Apply Configuration")
        }
        }
        if (!useExternalActions) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.output?.let { output ->
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null); Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text("Configuration generated", style = MaterialTheme.typography.titleMedium); Text("Ready to use") }
                }
            }
            GeneratorCard("Configuration") {
                Text(output.fileName)
                ConfigurationPreview(output.text)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Copy") }
                    FilledTonalButton(onClick = { onSave(output) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Save") }
                    FilledTonalButton(onClick = { onShare(output.text) }) { Text("Share") }
                    if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK) {
                        FilledTonalButton(onClick = { onImport(output.text) }) {
                            Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import")
                        }
                    }
                }
            }
            OutlinedButton(onClick = {
                advancedExpanded = true
                model.editConfiguration()
                scope.launch { scrollState.animateScrollTo(0) }
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Edit configuration")
            }
            OutlinedButton(onClick = model::regenerate, modifier = Modifier.fillMaxWidth()) {
                Text("Regenerate configuration")
            }
        }
        if (state.accountAddress != null && enabled && !useExternalActions) {
            OutlinedButton(onClick = model::requestResetAccount, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Reset account")
            }
        }
    }
    if (state.resetRequested) {
        AlertDialog(
            onDismissRequest = model::dismissResetAccount,
            title = { Text("Reset account?") },
            text = { Text("The current WARP account and generated configuration will be cleared from this app. Your editor settings and previously saved files will be kept. The next generation will register a new account.") },
            confirmButton = {
                TextButton(onClick = model::confirmResetAccount,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text("Reset account")
                }
            },
            dismissButton = {
                TextButton(onClick = model::dismissResetAccount) { Text("Cancel") }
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
    fun label(t: WarpViewModel.Transport) = if (t == WarpViewModel.Transport.BYEDPI) "ByeDPI (automatic)" else if (t == WarpViewModel.Transport.LOCAL_PROXY) "Local proxy" else "Direct"
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { GeneratorTile("API Connection", label(value), Icons.Filled.AccountTree, enabled, expanded) { expanded = true } }
            if (value == WarpViewModel.Transport.BYEDPI) IconButton(onClick = { settings = true }, enabled = enabled) {
                Icon(Icons.Filled.Settings, contentDescription = "ByeDPI settings")
            }
        }
        DropdownMenu(expanded && enabled, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) },
                    onClick = { expanded = false; change(option) },
                    trailingIcon = if (option == WarpViewModel.Transport.BYEDPI) {
                        {
                            IconButton(onClick = { expanded = false; settings = true }) {
                                Icon(Icons.Filled.Settings, contentDescription = "ByeDPI settings")
                            }
                        }
                    } else null)
            }
        }
    }
    if (settings && enabled) dpiSettings?.invoke { settings = false }
}
