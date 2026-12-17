package com.niefigger.hub.ui

import com.niefigger.hub.ui.dns.logicalModeLabel
import com.niefigger.hub.ui.dns.dnsTargetLabel
import androidx.compose.ui.res.stringResource
import com.niefigger.hub.R
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.RouteProfiles
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.NieFiggerHub
import androidx.compose.foundation.lazy.items
import com.niefigger.hub.fmt.ManagedDnsRules
import com.niefigger.hub.fmt.ManagedDnsRules.Rule
import com.niefigger.hub.ui.compose.HubTheme
import com.niefigger.hub.ui.dns.DnsRuleEditorSession
import com.niefigger.hub.ui.dns.DnsRuleDialogDraft
import com.niefigger.hub.ui.dns.DnsIpWizardDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DnsRulesActivity : ThemedActivity() {
    private lateinit var session: DnsRuleEditorSession
    private val editorState get() = session.editorState
    private var retainedForRecreation = false
    companion object {
        const val EXTRA_IP_RULE_NAME = "dns.ip.rule.name"
        const val EXTRA_IP_RULE_VALUES = "dns.ip.rule.values"
        const val EXTRA_IP_PROFILE = "dns.ip.profile"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = (lastCustomNonConfigurationInstance as? DnsRuleEditorSession)
            ?.takeIf { it.canRetain() } ?: DnsRuleEditorSession()
        setContent { HubTheme { Screen() } }
    }

    @Suppress("DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any? {
        retainedForRecreation = session.canRetain()
        return session.takeIf { retainedForRecreation }
    }

    override fun onDestroy() {
        if (!retainedForRecreation) editorState.close()
        super.onDestroy()
    }

    @Composable private fun Screen() {
        val baseline = editorState.loaded
        val rules = baseline?.rules.orEmpty()
        val profileId = baseline?.profileId.orEmpty()
        var profileName by session.profileName
        var remote by session.remote
        var bootstrapAvailable by session.bootstrapAvailable
        var installedSrs by session.installedSrs
        var installedGeoIp by session.installedGeoIp
        var ipWizard by session.ipWizard
        var routingSources by session.routingSources
        var copyPicker by session.copyPicker
        val ready = baseline != null
        val busy = editorState.busy
        // Match disabled toolbar Back while a rule transaction is publishing.
        BackHandler(enabled = busy) { }
        var error by session.error
        var editor by session.editor
        var deleting by session.deleting
        LaunchedEffect(Unit) {
            if (editorState.loaded != null) return@LaunchedEffect
            try {
                withContext(Dispatchers.IO) {
                    val routing = RouteProfiles.activeInputs()
                    val id = routing.id
                    val json = routing.dnsRulesJson ?: "[]"
                    val name = routing.name
                    val parsed = ManagedDnsRules.decode(json)
                    val useRemote = routing.dnsMain != "direct_only"
                    val bootstrap = runCatching {
                        com.niefigger.hub.config.dns.BootstrapDnsPolicy.select(
                            DataStore.dnsBootstrapPreset, DataStore.dnsBootstrapAddress, DataStore.dnsBootstrapTlsName)
                    }
                    val useBootstrap = bootstrap.getOrNull() != null
                    val sets = NieFiggerHub.application.externalAssets.listFiles().orEmpty()
                        .filter { it.isFile && it.length() > 0 && it.name.matches(Regex("geosite-[A-Za-z0-9._!-]+[.]srs")) }
                        .map { "geosite:" + it.name.removePrefix("geosite-").removeSuffix(".srs") }.distinct().sorted()
                    val geoIp = (NieFiggerHub.application.externalAssets.listFiles().orEmpty()
                        .filter { it.isFile && it.length() > 0 && it.name.matches(Regex("geoip-[A-Za-z0-9._!-]+[.]srs")) }
                        .map { "geoip:" + it.name.removePrefix("geoip-").removeSuffix(".srs") } + "geoip:private").distinct().sorted()
                    val sources = routing.rules.filter { it.domains.isNotBlank() }
                        .map { it.displayName(this@DnsRulesActivity) to it.domains }
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed || !editorState.load(id, json, parsed)) return@withContext
                        bootstrapAvailable = useBootstrap; installedSrs = sets; routingSources = sources
                        profileName = name; remote = useRemote
                        installedGeoIp = geoIp
                        if (bootstrap.isFailure) error = getString(R.string.dns_rules_bootstrap_invalid)
                        if (intent.hasExtra(EXTRA_IP_RULE_VALUES)) {
                            if (intent.getStringExtra(EXTRA_IP_PROFILE) != id) error = getString(R.string.dns_routing_profile_changed)
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (!isFinishing && !isDestroyed) error = e.message ?: getString(R.string.dns_rules_load_error) }
        }
        fun save(next: List<Rule>) {
            if (isFinishing || isDestroyed) return
            val request = editorState.begin(baseline, next) ?: return
            error = null
            lifecycleScope.launch {
                try {
                    val json = withContext(Dispatchers.IO) {
                        val value = ManagedDnsRules.encode(request.rules)
                        RouteProfiles.saveActiveDnsRules(request.baseline.profileId, request.baseline.source, value)
                        value
                    }
                    if (!isFinishing && !isDestroyed && editorState.commit(request, json)) {
                        session.clearDialogs()
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (!isFinishing && !isDestroyed) error = e.message ?: getString(R.string.dns_rules_save_error)
                }
                finally { editorState.finish(request) }
            }
        }
        val plan = remember(rules, remote, bootstrapAvailable) {
            ManagedDnsRules.plan(rules, remote, bootstrapAvailable)
        }
        val ipContext = intent.hasExtra(EXTRA_IP_RULE_VALUES)
        val ipName = intent.getStringExtra(EXTRA_IP_RULE_NAME).orEmpty().ifBlank { "Destination IP" }
        val ipInput = intent.getStringExtra(EXTRA_IP_RULE_VALUES).orEmpty()
        val ipContextValid = ready && ipContext &&
            intent.getStringExtra(EXTRA_IP_PROFILE) == profileId && ipInput.isNotBlank()
        val ipLookup = remember(rules, ipContextValid, ipName, ipInput) {
            if (ipContextValid) runCatching {
                ManagedDnsRules.existingDestinationIpPair(rules, ipName, ipInput)
            } else null
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onBackPressedDispatcher.onBackPressed() }, enabled = !busy) { Text(stringResource(R.string.sc_ui_back)) }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.editor_dns_rules), style = MaterialTheme.typography.titleLarge)
                        Text(profileName, style = MaterialTheme.typography.labelMedium)
                    }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text(stringResource(R.string.dns_rules_processing_order), style = MaterialTheme.typography.bodyMedium)
                        if (!remote) Text(stringResource(R.string.dns_rules_remote_paused), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        if (!ready && error == null) CircularProgressIndicator()
                        Button(onClick = { session.openRule(baseline, Rule()) }, enabled = ready && !busy && rules.size < 256,
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.dns_rule_add)) }
                        OutlinedButton(onClick = { copyPicker = true }, enabled = ready && !busy && rules.size < 256 && routingSources.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.dns_rule_copy_from_routing)) }
                        if (ipContext) {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(R.string.editor_dns_by_destination_ip), style = MaterialTheme.typography.titleMedium)
                                    Text(ipName, style = MaterialTheme.typography.bodyMedium)
                                    Text(ipInput, style = MaterialTheme.typography.bodySmall, maxLines = 5)
                                    val pair = ipLookup?.getOrNull()
                                    Text(when {
                                        ipLookup?.isFailure == true -> ipLookup.exceptionOrNull()?.message.orEmpty()
                                        pair != null -> stringResource(R.string.dns_ip_template_exists)
                                        ipContextValid -> stringResource(R.string.dns_ip_template_empty)
                                        else -> stringResource(R.string.dns_ip_template_other_profile)
                                    }, style = MaterialTheme.typography.bodySmall)
                                    Button(onClick = {
                                        if (baseline != null && editorState.loaded === baseline && !editorState.busy) {
                                            error = null
                                            ipWizard = DnsIpWizardDraft(baseline, pair?.first()?.target ?: "dns-direct",
                                                pair?.last()?.target ?: "dns-local")
                                        }
                                    },
                                        enabled = ipContextValid && !busy && ipLookup?.isSuccess == true &&
                                            (pair != null || rules.size <= 254),
                                        modifier = Modifier.fillMaxWidth()) {
                                        Text(if (pair != null) stringResource(R.string.dns_ip_template_edit) else stringResource(R.string.dns_ip_template_create))
                                    }
                                }
                            }
                        }
                        if (ready && rules.isEmpty()) Text(stringResource(R.string.dns_rules_empty))
                    }
                    itemsIndexed(rules, key = { _, rule -> rule.id }) { index, rule ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(rule.name, style = MaterialTheme.typography.titleMedium)
                                        val sets = ManagedDnsRules.ruleSets(rule)
                                        val geoIp = ManagedDnsRules.responseRuleSets(rule)
                                        if (geoIp.isNotEmpty()) {
                                            Text(stringResource(R.string.dns_rule_geoip_list, geoIp.joinToString()), style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                            if (geoIp.any { it !in installedGeoIp }) Text(stringResource(R.string.dns_rule_geoip_missing), color = MaterialTheme.colorScheme.error)
                                        }
                                        if (rule.domains.isNotBlank()) Text(rule.domains, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                        if (sets.isNotEmpty()) {
                                            Text(stringResource(R.string.dns_rule_geosite_count, sets.size), style = MaterialTheme.typography.bodySmall)
                                            if (sets.any { it !in installedSrs }) Text(stringResource(R.string.dns_rule_srs_missing), color = MaterialTheme.colorScheme.error)
                                        }
                                        if (rule.domains.isBlank() && sets.isEmpty()) Text(stringResource(R.string.dns_rule_no_domain_restriction), style = MaterialTheme.typography.bodySmall)
                                        val actionLabel = when (ManagedDnsRules.operation(rule)) {
                                            "evaluate" -> stringResource(R.string.dns_rule_evaluate_with, dnsTargetLabel(rule.target))
                                            "respond" -> stringResource(R.string.dns_rule_respond)
                                            else -> dnsTargetLabel(rule.target)
                                        }
                                        Text(actionLabel + if (rule.queries.isBlank()) "" else " · " + rule.queries)
                                        rules.firstOrNull { it.id == ManagedDnsRules.responseId(rule) }?.let {
                                            Text(stringResource(R.string.dns_rule_match_response_named, it.name), style = MaterialTheme.typography.bodySmall)
                                        }
                                        tuningSummary(rule).takeIf { it.isNotEmpty() }?.let {
                                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        plan.paused[rule.id]?.let {
                                            Text(stringResource(R.string.dns_rule_paused, stringResource(when (it) {
                                                ManagedDnsRules.Pause.REMOTE_UNAVAILABLE -> R.string.dns_pause_remote
                                                ManagedDnsRules.Pause.BOOTSTRAP_UNAVAILABLE -> R.string.dns_pause_bootstrap
                                                ManagedDnsRules.Pause.EVALUATE_UNAVAILABLE -> R.string.dns_pause_evaluate
                                            })), color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                    Switch(checked = rule.enabled, onCheckedChange = { enabled ->
                                        save(rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                                    }, enabled = !busy)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    TextButton(enabled = !busy && index > 0, onClick = {
                                        save(rules.toMutableList().apply { add(index - 1, removeAt(index)) })
                                    }) { Text("↑") }
                                    TextButton(enabled = !busy && index < rules.lastIndex, onClick = {
                                        save(rules.toMutableList().apply { add(index + 1, removeAt(index)) })
                                    }) { Text("↓") }
                                    TextButton(enabled = !busy, onClick = { session.openRule(baseline, rule) }) { Text(stringResource(R.string.editor_edit)) }
                                    TextButton(enabled = !busy, onClick = { deleting = rule }) { Text(stringResource(R.string.editor_delete)) }
                                }
                            }
                        }
                    }
                }
            }
        }
        ipWizard?.let { draft ->
            val name = intent.getStringExtra(EXTRA_IP_RULE_NAME).orEmpty().ifBlank { "Destination IP" }
            val input = intent.getStringExtra(EXTRA_IP_RULE_VALUES).orEmpty()
            val lookup = remember(rules, name, input) {
                runCatching { ManagedDnsRules.existingDestinationIpPair(rules, name, input) }
            }
            val existing = lookup.getOrNull()
            var initialTarget by draft.initialTarget
            var matchedTarget by draft.matchedTarget
            var wizardError by draft.error
            val available = ManagedDnsRules.targets.filter { (tag, _) ->
                (tag != "dns-remote" || remote) && (tag != "dns-bootstrap" || bootstrapAvailable)
            }.map { (tag, _) -> tag to dnsTargetLabel(tag) }
            fun choices(current: String, original: String?) = available + ManagedDnsRules.targets
                .filter { (tag, _) -> tag == current && tag == original && available.none { it.first == tag } }
                .map { (tag, _) -> tag to getString(R.string.dns_rule_label_paused, dnsTargetLabel(tag)) }
            AlertDialog(onDismissRequest = { if (!busy) ipWizard = null },
                title = { Text(stringResource(R.string.editor_dns_by_destination_ip)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(input, style = MaterialTheme.typography.bodySmall)
                        Choice(stringResource(R.string.dns_ip_evaluate_with), initialTarget, choices(initialTarget, existing?.first()?.target).filter { it.first != "block" }) { initialTarget = it }
                        Choice(stringResource(R.string.dns_ip_match_with), matchedTarget, choices(matchedTarget, existing?.last()?.target)) { matchedTarget = it }
                        Text(if (existing != null) stringResource(R.string.dns_ip_template_update_note)
                            else stringResource(R.string.dns_ip_template_create_note))
                        (lookup.exceptionOrNull()?.message ?: wizardError ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = { TextButton(enabled = !busy && draft.baseline === baseline && lookup.isSuccess && (existing != null || rules.size <= 254), onClick = {
                    try {
                        if (editorState.loaded !== draft.baseline || session.ipWizard.value !== draft) return@TextButton
                        val next = ManagedDnsRules.saveDestinationIp(rules, name, input, initialTarget, matchedTarget)
                        val pair = requireNotNull(ManagedDnsRules.existingDestinationIpPair(next, name, input))
                        val missing = pair.flatMap { ManagedDnsRules.responseRuleSets(it) }.filterNot { it in installedGeoIp }
                        require(missing.isEmpty()) { getString(R.string.dns_geoip_install_missing, missing.joinToString()) }
                        wizardError = null
                        save(next)
                    } catch (e: Exception) { wizardError = e.message ?: getString(R.string.dns_ip_rule_invalid) }
                }) { Text(if (existing != null) stringResource(R.string.dns_ip_save_rules) else stringResource(R.string.dns_ip_create_rules)) } },
                dismissButton = { TextButton(enabled = !busy, onClick = { ipWizard = null }) { Text(stringResource(R.string.editor_cancel)) } })
        }
        if (copyPicker) {
            AlertDialog(onDismissRequest = { copyPicker = false }, title = { Text(stringResource(R.string.dns_copy_domain_conditions)) }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.dns_copy_domain_conditions_note))
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        itemsIndexed(routingSources) { _, (name, domains) ->
                            TextButton(onClick = {
                                try {
                                    session.openRule(baseline, ManagedDnsRules.copyDomainConditions(name, domains))
                                    copyPicker = false; error = null
                                } catch (e: Exception) { error = e.message ?: getString(R.string.dns_copy_domains_error); copyPicker = false }
                            }, modifier = Modifier.fillMaxWidth()) { Text(name) }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { copyPicker = false }) { Text(stringResource(R.string.editor_cancel)) } })
        }
        editor?.let { draft ->
            val original = draft.rule
            key(draft) {
                val index = rules.indexOfFirst { it.id == original.id }
                val priorEvaluations = (if (index < 0) rules else rules.take(index))
                    .filter { ManagedDnsRules.operation(it) == "evaluate" }
                RuleDialog(draft, priorEvaluations, installedSrs, installedGeoIp, bootstrapAvailable, busy, error, onDismiss = { if (!busy) { editor = null; error = null } }) { updated ->
                    if (editorState.loaded !== draft.baseline || session.editor.value !== draft) return@RuleDialog
                    val next = if (rules.any { it.id == updated.id }) rules.map { if (it.id == updated.id) updated else it } else rules + updated
                    save(next)
                }
            }
        }
        deleting?.let { rule ->
            AlertDialog(onDismissRequest = { if (!busy) deleting = null },
                title = { Text(stringResource(R.string.routing_delete_named, rule.name)) },
                text = { Text(error ?: stringResource(R.string.dns_delete_evaluate_note)) },
                confirmButton = { TextButton(enabled = !busy, onClick = { save(rules.filter { it.id != rule.id }) }) { Text(stringResource(R.string.editor_delete)) } },
                dismissButton = { TextButton(enabled = !busy, onClick = { deleting = null }) { Text(stringResource(R.string.editor_cancel)) } })
        }
    }

    @Composable private fun RuleDialog(draft: DnsRuleDialogDraft, evaluations: List<Rule>, installedSrs: List<String>,
        installedGeoIp: List<String>, bootstrapAvailable: Boolean, busy: Boolean, saveError: String?, onDismiss: () -> Unit, onSave: (Rule) -> Unit) {
        val rule = draft.rule
        var name by draft.name
        var domains by draft.domains
        var selectedSrs by draft.selectedSrs
        var srsPicker by draft.srsPicker
        var queries by draft.queries
        var match by draft.match
        var target by draft.target
        var operation by draft.operation
        var logicalMode by draft.logicalMode
        var responseFrom by draft.responseFrom
        var responseCode by draft.responseCode
        var responseIp by draft.responseIp
        var responseCidrs by draft.responseCidrs
        var responseSrs by draft.responseSrs
        var geoIpPicker by draft.geoIpPicker
        var queryTimeout by draft.queryTimeout
        var rewriteTtl by draft.rewriteTtl
        var cacheMode by draft.cacheMode
        var removeClientSubnet by draft.removeClientSubnet
        var advanced by draft.advanced
        val performsQuery = operation == "evaluate" || (operation == "route" && target != "block")
        var error by draft.error
        AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.dns_rule_label)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.editor_rule_name)) }, singleLine = true)
                OutlinedTextField(domains, { domains = it }, label = { Text(stringResource(R.string.dns_rule_domains)) },
                    supportingText = { Text(stringResource(R.string.dns_rule_domain_prefixes)) })
                OutlinedButton(onClick = { srsPicker = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.dns_rule_select_geosite_count, selectedSrs.size))
                }
                if (selectedSrs.isNotEmpty()) Text(selectedSrs.sorted().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                val missing = selectedSrs.filterNot { it in installedSrs }
                if (missing.isNotEmpty()) Text(stringResource(R.string.dns_rule_missing_srs_install, missing.joinToString()), color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.dns_rule_domain_match))
                Row {
                    FilterChip(selected = match == "suffix", onClick = { match = "suffix" }, label = { Text(stringResource(R.string.dns_rule_suffix)) })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = match == "exact", onClick = { match = "exact" }, label = { Text(stringResource(R.string.dns_rule_exact)) })
                }
                OutlinedTextField(queries, { queries = it }, label = { Text(stringResource(R.string.dns_rule_query_types)) },
                    supportingText = { Text("A, AAAA, HTTPS, TXT, MX…") })
                if (responseFrom.isEmpty() && operation != "respond") {
                    val policy = com.niefigger.hub.fmt.LogicalRulePolicy
                    Choice(stringResource(R.string.editor_match_logic), logicalMode, policy.modes.map { it to logicalModeLabel(it) }) { logicalMode = it }
                    if (logicalMode.isNotEmpty()) Text(stringResource(R.string.dns_rule_match_logic_note),
                        style = MaterialTheme.typography.bodySmall)
                }
                Choice(stringResource(R.string.dns_rule_action), operation, listOf("route" to stringResource(R.string.dns_rule_route_or_block), "evaluate" to stringResource(R.string.dns_rule_evaluate), "respond" to stringResource(R.string.dns_rule_respond))) {
                    operation = it
                    if (it == "respond") logicalMode = ""
                    if (it == "evaluate") {
                        responseFrom = ""; responseCode = ""; responseIp = ""; responseCidrs = ""; responseSrs = emptySet()
                        if (target == "block") target = "dns-direct"
                    }
                }
                if (operation != "respond") {
                    val servers = ManagedDnsRules.targets.filter { operation == "route" || it.first != "block" }
                        .map { (tag, _) ->
                            tag to if (tag == "dns-bootstrap" && !bootstrapAvailable)
                                stringResource(R.string.dns_rule_bootstrap_unconfigured) else dnsTargetLabel(tag)
                        }
                    Choice(stringResource(R.string.editor_dns_target), target, servers) { target = it }
                    if (target == "dns-local") Text(
                        if (DataStore.serviceMode == com.niefigger.hub.Key.MODE_VPN)
                            stringResource(R.string.dns_rule_system_vpn_note)
                        else stringResource(R.string.dns_rule_system_root_note),
                        style = MaterialTheme.typography.bodySmall)
                    if (target == "dns-bootstrap" && !bootstrapAvailable) Text(stringResource(R.string.dns_rule_bootstrap_paused_note), style = MaterialTheme.typography.bodySmall)
                }
                if (operation == "evaluate") Text(stringResource(R.string.dns_rule_evaluate_note))
                else {
                    val refs = evaluations.map { it.id to (if (it.enabled) it.name else stringResource(R.string.dns_label_disabled, it.name)) }
                    Choice(stringResource(R.string.dns_rule_match_response), responseFrom, listOf("" to stringResource(R.string.ssh_auth_type_none)) + refs) {
                        responseFrom = it
                        if (it.isNotEmpty()) logicalMode = ""
                        if (it.isEmpty()) { responseCode = ""; responseIp = ""; responseCidrs = ""; responseSrs = emptySet() }
                    }
                    if (responseFrom.isNotEmpty()) {
                        Choice(stringResource(R.string.dns_rule_response_code), responseCode, listOf("" to stringResource(R.string.editor_any)) + ManagedDnsRules.responseCodes.map { it to it }) { responseCode = it }
                        Choice(stringResource(R.string.dns_rule_response_ip), responseIp, listOf("" to stringResource(R.string.dns_rule_ip_filter), "any" to stringResource(R.string.dns_rule_contains_ip), "private" to stringResource(R.string.dns_rule_private_ip))) {
                            responseIp = it
                            if (it.isNotEmpty()) { responseCidrs = ""; responseSrs = emptySet() }
                        }
                        Text(stringResource(R.string.dns_rule_response_ip_note),
                            style = MaterialTheme.typography.bodySmall)
                        if (responseIp.isEmpty()) {
                            OutlinedTextField(responseCidrs, { responseCidrs = it },
                                label = { Text(stringResource(R.string.dns_rule_response_cidr)) },
                                supportingText = { Text(stringResource(R.string.dns_rule_response_ip_hint)) })
                            OutlinedButton(onClick = { geoIpPicker = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.dns_rule_select_geoip_count, responseSrs.size))
                            }
                            if (responseSrs.isNotEmpty()) Text(responseSrs.sorted().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                            val missingGeoIp = responseSrs.filterNot { it in installedGeoIp }
                            if (missingGeoIp.isNotEmpty()) Text(stringResource(R.string.dns_rule_geoip_missing_list, missingGeoIp.joinToString()), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (operation == "respond") Text(stringResource(R.string.dns_rule_respond_note))
                }
                if (performsQuery) {
                    TextButton(onClick = { advanced = !advanced }) {
                        Text(if (advanced) stringResource(R.string.dns_rule_hide_options) else stringResource(R.string.dns_rule_advanced_options))
                    }
                    if (advanced) {
                        Choice(stringResource(R.string.dns_rule_query_timeout), queryTimeout, listOf("" to stringResource(R.string.dns_rule_global_default)) +
                            ManagedDnsRules.queryTimeouts.zip(resources.getStringArray(R.array.dns_timeout_names).drop(1))) { queryTimeout = it }
                        OutlinedTextField(rewriteTtl, { rewriteTtl = it }, label = { Text(stringResource(R.string.dns_rule_rewrite_ttl)) },
                            singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                            supportingText = { Text(stringResource(R.string.dns_rule_ttl_hint)) })
                        Choice(stringResource(R.string.dns_rule_cache), cacheMode, listOf("" to stringResource(R.string.dns_rule_global_default), "no_optimistic" to stringResource(R.string.dns_rule_disable_optimistic),
                            "no_cache" to stringResource(R.string.dns_rule_disable_cache))) { cacheMode = it }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.dns_rule_remove_ecs))
                                Text(stringResource(R.string.dns_rule_remove_ecs_note), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = removeClientSubnet, onCheckedChange = { removeClientSubnet = it })
                        }
                    }
                } else if (operation == "respond") {
                    Text(stringResource(R.string.dns_rule_evaluate_options_note), style = MaterialTheme.typography.bodySmall)
                }
                (error ?: saveError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(enabled = !busy, onClick = {
                try {
                    val ttl = if (performsQuery && rewriteTtl.isNotBlank()) {
                        requireNotNull(rewriteTtl.trim().toLongOrNull()) { getString(R.string.dns_ttl_not_integer) }
                    } else null
                    val updated = rule.copy(name = name.trim(), domains = domains, queries = queries, match = match, target = target,
                        operation = operation, responseFrom = responseFrom, responseCode = responseCode,
                        responseIp = responseIp, responseCidrs = responseCidrs,
                        queryTimeout = queryTimeout.takeIf { performsQuery && it.isNotEmpty() },
                        rewriteTtl = ttl, cacheMode = cacheMode.takeIf { performsQuery && it.isNotEmpty() },
                        removeClientSubnet = true.takeIf { performsQuery && removeClientSubnet },
                        logicalMode = logicalMode.takeIf { it.isNotEmpty() && responseFrom.isEmpty() && operation != "respond" },
                        srs = selectedSrs.sorted().takeIf { it.isNotEmpty() },
                        responseSrs = responseSrs.sorted().takeIf { responseFrom.isNotEmpty() && it.isNotEmpty() })
                    ManagedDnsRules.validate(updated); error = null; onSave(updated)
                } catch (e: Exception) { error = e.message ?: getString(R.string.dns_rule_invalid) }
            }) { Text(stringResource(R.string.editor_save)) }
        }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.editor_cancel)) } })
        if (srsPicker) {
            SrsPicker("Geosite SRS", installedSrs, selectedSrs, { srsPicker = false }) {
                selectedSrs = it; srsPicker = false
            }
        }
        if (geoIpPicker) {
            SrsPicker(stringResource(R.string.dns_geoip_response), installedGeoIp, responseSrs, { geoIpPicker = false }) {
                responseSrs = it; geoIpPicker = false
            }
        }
    }

    @Composable private fun SrsPicker(title: String, installed: List<String>, initial: Set<String>, dismiss: () -> Unit, apply: (Set<String>) -> Unit) {
        var search by remember { mutableStateOf("") }
        var selected by remember { mutableStateOf(initial) }
        val entries = (installed + initial).distinct().sorted().filter { it.contains(search, ignoreCase = true) }
        AlertDialog(onDismissRequest = dismiss, title = { Text("$title · ${selected.size}") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(search, { search = it }, singleLine = true, label = { Text(stringResource(R.string.ui_search)) })
                if (entries.isEmpty()) Text(stringResource(R.string.dns_rule_sets_no_matches))
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(entries, key = { it }) { tag ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = tag in selected, onCheckedChange = { checked ->
                                selected = if (checked) selected + tag else selected - tag
                            })
                            Text(if (tag in installed) tag else stringResource(R.string.dns_label_missing, tag))
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { apply(selected) }) { Text(stringResource(R.string.editor_apply)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.editor_cancel)) } })
    }

    private fun tuningSummary(rule: Rule): String = buildList {
        if (ManagedDnsRules.performsQuery(rule)) {
            val timeouts = ManagedDnsRules.queryTimeouts
            val labels = resources.getStringArray(R.array.dns_timeout_names)
            rule.queryTimeout?.let { timeout ->
                val index = timeouts.indexOf(timeout)
                if (index >= 0) add(getString(R.string.dns_rule_tuning_timeout, labels[index + 1]))
            }
            rule.rewriteTtl?.let { add(getString(R.string.dns_rule_tuning_ttl, it)) }
            when (rule.cacheMode) {
                "no_cache" -> add(getString(R.string.dns_rule_disable_cache))
                "no_optimistic" -> add(getString(R.string.dns_rule_disable_optimistic))
            }
            if (rule.removeClientSubnet == true) add(getString(R.string.dns_rule_remove_ecs))
        }
    }.joinToString(" · ")

    @Composable private fun Choice(label: String, selected: String, options: List<Pair<String, String>>, change: (String) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Box {
                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(options.firstOrNull { it.first == selected }?.second ?: stringResource(R.string.editor_select))
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    options.forEach { (value, title) ->
                        DropdownMenuItem(text = { Text(title) }, onClick = { expanded = false; change(value) })
                    }
                }
            }
        }
    }
}
