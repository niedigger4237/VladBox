package com.niefigger.hub.ui.compose

import com.niefigger.hub.ui.dns.logicalModeLabel
import com.niefigger.hub.ui.dns.dnsTargetLabel
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.ui.RouteSettingsActivity
import com.niefigger.hub.ui.ProfileSelectActivity
import com.niefigger.hub.ui.AppListActivity

fun installRouteEditor(activity: RouteSettingsActivity, host: ComposeView) {
    host.setContent {
        HubTheme {
            val revision by activity.editorRevision.collectAsState()
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                    Row(Modifier.height(56.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { activity.onBackPressedDispatcher.onBackPressed() }) { Icon(painterResource(R.drawable.ic_navigation_close), stringResource(android.R.string.cancel)) }
                        Text(stringResource(R.string.cag_route), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (DataStore.editingId != 0L) TextButton(onClick = { activity.editorDelete() }) { Text(stringResource(R.string.editor_delete)) }
                        IconButton(onClick = { activity.editorSave() }) { Text("✓", style = MaterialTheme.typography.headlineSmall) }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        RouteField(stringResource(R.string.editor_rule_name), DataStore.routeName) { DataStore.routeName = it }
                        var custom by remember { mutableStateOf(DataStore.serverConfig) }
                        OutlinedTextField(custom, { custom = it; DataStore.serverConfig = it },
                            Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.editor_custom_configuration)) })
                        AdvancedRouteConditions(custom) { custom = it; DataStore.serverConfig = it }
                        LogicalMatchChoice(custom) { custom = it; DataStore.serverConfig = it }
                        Text(stringResource(R.string.cag_route), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                        key(revision) {
                            OutlinedButton(onClick = { activity.selectAppList.launch(Intent(activity, AppListActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.editor_applications) + " · " + DataStore.routePackages.lines().count { it.isNotBlank() })
                            }
                            RouteField(stringResource(R.string.editor_domain_names), DataStore.routeDomain, stringResource(R.string.editor_domains_suffixes_regular_expressions_or_geosite_selectors)) { DataStore.routeDomain = it }
                            Button(onClick = { activity.showInstalledSrs() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_select_srs_rule_sets)) }
                            RouteField(stringResource(R.string.editor_destination_ip_addresses), DataStore.routeIP, stringResource(R.string.editor_ip_addresses_cidr_ranges_or_geoip_selectors)) { DataStore.routeIP = it }
                            RouteField(stringResource(R.string.editor_destination_ports), DataStore.routePort, stringResource(R.string.editor_remote_service_ports_or_port_ranges)) { DataStore.routePort = it }
                            RouteField(stringResource(R.string.editor_source_ip_addresses), DataStore.routeSource, stringResource(R.string.editor_client_ip_addresses_or_cidr_ranges)) { DataStore.routeSource = it }
                            RouteField(stringResource(R.string.editor_source_ports), DataStore.routeSourcePort, stringResource(R.string.editor_client_ports_or_port_ranges)) { DataStore.routeSourcePort = it }
                            RouteChoice(stringResource(R.string.editor_transport_protocol), arrayOf(stringResource(R.string.editor_any), "TCP", "UDP", "ICMP (VPN / ROOT TUN)"),
                                arrayOf("", "tcp", "udp", "icmp"), DataStore.routeNetwork) {
                                DataStore.routeNetwork = it; activity.refreshEditor()
                            }
                            RouteField(stringResource(R.string.editor_protocol), DataStore.routeProtocol, stringResource(R.string.editor_application_layer_protocol)) { DataStore.routeProtocol = it }
                            RouteChoice(stringResource(R.string.editor_outbound_action), activity.resources.getStringArray(R.array.outbound_entry), activity.resources.getStringArray(R.array.outbound_value), DataStore.routeOutbound.toString()) {
                                if (it == "3") activity.selectProfileForAdd.launch(Intent(activity, ProfileSelectActivity::class.java))
                                else { it.toIntOrNull()?.let { value -> DataStore.routeOutbound = value }; activity.refreshEditor() }
                            }
                            RouteDnsTargetChoice(custom) { custom = it; DataStore.serverConfig = it }
                            OutlinedButton(onClick = {
                                val ip = DataStore.routeIP
                                val other = listOf(DataStore.routeDomain, DataStore.routePort, DataStore.routeSourcePort,
                                    DataStore.routeSource, DataStore.routeNetwork, DataStore.routeProtocol, DataStore.routePackages)
                                if (ip.isBlank() || other.any { it.isNotBlank() } || DataStore.serverConfig.isNotBlank()) {
                                    android.widget.Toast.makeText(activity, R.string.routing_ip_only_required, android.widget.Toast.LENGTH_LONG).show()
                                } else {
                                    activity.startActivity(Intent(activity, com.niefigger.hub.ui.DnsRulesActivity::class.java)
                                        .putExtra(com.niefigger.hub.ui.DnsRulesActivity.EXTRA_IP_RULE_NAME, DataStore.routeName)
                                        .putExtra(com.niefigger.hub.ui.DnsRulesActivity.EXTRA_IP_RULE_VALUES, ip)
                                        .putExtra(com.niefigger.hub.ui.DnsRulesActivity.EXTRA_IP_PROFILE,
                                            com.niefigger.hub.database.RouteProfiles.selectedId()))
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_dns_by_destination_ip)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun RouteField(label: String, initial: String, hint: String? = null, change: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    OutlinedTextField(value, { value = it; change(it) }, Modifier.fillMaxWidth(), label = { Text(label) }, supportingText = { hint?.let { Text(it) } })
}

@Composable private fun RouteChoice(label: String, entries: Array<String>, values: Array<String>, selected: String, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(entries.getOrNull(values.indexOf(selected)) ?: selected) }
            DropdownMenu(expanded, { expanded = false }) {
                entries.forEachIndexed { index, entry ->
                    DropdownMenuItem(text = { Text(entry) }, onClick = { expanded = false; values.getOrNull(index)?.let(change) })
                }
            }
        }
    }
}

@Composable private fun AdvancedRouteConditions(config: String, change: (String) -> Unit) {
    var draft by remember { mutableStateOf<com.niefigger.hub.fmt.RouteAdvancedConditions.Fields?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val active = com.niefigger.hub.fmt.RouteAdvancedConditions.hasConditions(config)
    OutlinedButton(onClick = {
        try {
            draft = com.niefigger.hub.fmt.RouteAdvancedConditions.read(config)
            error = null
        } catch (e: Exception) {
            error = e.message ?: "Invalid custom configuration"
        }
    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (active) R.string.routing_configured_conditions else R.string.editor_advanced_conditions)) }
    if (draft == null) error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    draft?.let { fields ->
        AlertDialog(onDismissRequest = { draft = null; error = null },
            title = { Text(stringResource(R.string.editor_advanced_conditions)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RouteChoice(stringResource(R.string.editor_ip_version), arrayOf(stringResource(R.string.editor_any), "IPv4", "IPv6"), arrayOf("", "4", "6"), fields.ipVersion) {
                        draft = fields.copy(ipVersion = it)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_private_destination_ip), Modifier.weight(1f))
                        Switch(fields.destinationPrivate, { draft = fields.copy(destinationPrivate = it) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_private_source_ip), Modifier.weight(1f))
                        Switch(fields.sourcePrivate, { draft = fields.copy(sourcePrivate = it) })
                    }
                    OutlinedTextField(fields.packageRegex, { draft = fields.copy(packageRegex = it) },
                        label = { Text(stringResource(R.string.editor_package_name_regex)) },
                        supportingText = { Text(stringResource(R.string.editor_one_expression_per_line_ordinary_vpn_only_the_rule_is_paused_in_root_modes)) })
                    Text(stringResource(R.string.editor_advanced_traffic_conditions_do_not_generate_dns_rules_use_dns_rules_for_separate_dns_policy),
                        style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        change(com.niefigger.hub.fmt.RouteAdvancedConditions.update(config, fields))
                        draft = null; error = null
                    } catch (e: Exception) { error = e.message ?: "Invalid condition" }
                }) { Text(stringResource(R.string.editor_apply)) }
            },
            dismissButton = { TextButton(onClick = { draft = null; error = null }) { Text(stringResource(R.string.editor_cancel)) } })
    }
}

@Composable private fun LogicalMatchChoice(config: String, change: (String) -> Unit) {
    val policy = com.niefigger.hub.fmt.LogicalRulePolicy
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    RouteChoice(stringResource(R.string.editor_match_logic), policy.modes.map(context::logicalModeLabel).toTypedArray(), policy.modes.toTypedArray(), policy.mode(config)) {
        try { change(policy.update(config, it)); error = null }
        catch (e: Exception) { error = e.message ?: "Invalid logical rule" }
    }
    if (policy.mode(config).isNotEmpty()) Text(
        stringResource(R.string.routing_match_logic_note),
        style = MaterialTheme.typography.bodySmall)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable private fun RouteDnsTargetChoice(config: String, change: (String) -> Unit) {
    val policy = com.niefigger.hub.fmt.RouteDnsChoice
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    RouteChoice(stringResource(R.string.editor_dns_target), policy.choices.map { context.dnsTargetLabel(it.first) }.toTypedArray(),
        policy.choices.map { it.first }.toTypedArray(), policy.read(config)) {
        try { change(policy.update(config, it)); error = null }
        catch (e: Exception) { error = e.message ?: "Invalid DNS target" }
    }
    Text(stringResource(R.string.editor_automatic_follows_dns_routing_policy_explicit_targets_apply_even_when_enable_dns_routing_is_off_they_require_domain_application_only_conditions),
        style = MaterialTheme.typography.bodySmall)
    val target = runCatching { policy.validatedTarget(config) }
    if (target.isFailure) Text(stringResource(R.string.editor_invalid_dns_target_select_a_supported_target_or_automatic), color = MaterialTheme.colorScheme.error)
    val selected = target.getOrNull().orEmpty()
    if (selected == "dns-remote" && DataStore.dnsMain == "direct_only")
        Text(stringResource(R.string.routing_dns_remote_paused), color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (selected.isNotEmpty() && DataStore.routePackages.isNotBlank() &&
        DataStore.serviceMode != com.niefigger.hub.Key.MODE_VPN)
        Text(stringResource(R.string.editor_application_scoped_dns_targets_are_paused_outside_ordinary_vpn_mode), color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (policy.read(config) == "dns-bootstrap" && DataStore.dnsBootstrapPreset == "system")
        Text(stringResource(R.string.editor_bootstrap_currently_uses_system_dns), style = MaterialTheme.typography.bodySmall)
    if (DataStore.serviceMode != com.niefigger.hub.Key.MODE_VPN &&
        (policy.read(config) == "dns-local" || policy.read(config) == "dns-bootstrap" && DataStore.dnsBootstrapPreset == "system"))
        Text(stringResource(R.string.editor_bundled_root_on_android_10_uses_the_active_physical_network_s_dns_servers_active_or_strict_android_private_dns_pauses_that_resolver_external_cores_may_behave_differently_choose_explicit_encrypted_direct_dns_if_needed),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
