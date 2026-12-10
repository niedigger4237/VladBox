package com.niefigger.hub.ui

import android.os.Bundle
import androidx.activity.compose.setContent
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
                        .map { it.displayName() to it.domains }
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed || !editorState.load(id, json, parsed)) return@withContext
                        bootstrapAvailable = useBootstrap; installedSrs = sets; routingSources = sources
                        profileName = name; remote = useRemote
                        installedGeoIp = geoIp
                        if (bootstrap.isFailure) error = "Invalid Bootstrap DNS settings. Check DNS Settings."
                        if (intent.hasExtra(EXTRA_IP_RULE_VALUES)) {
                            if (intent.getStringExtra(EXTRA_IP_PROFILE) != id) error = "Routing profile changed. Reopen the IP rule."
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (!isFinishing && !isDestroyed) error = e.message ?: "Cannot load DNS rules" }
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
                    if (!isFinishing && !isDestroyed) error = e.message ?: "Unable to save DNS rules"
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
                    TextButton(onClick = { finish() }, enabled = !busy) { Text("Back") }
                    Column(Modifier.weight(1f)) {
                        Text("DNS Rules", style = MaterialTheme.typography.titleLarge)
                        Text(profileName, style = MaterialTheme.typography.labelMedium)
                    }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text("Required server bootstrap rules run first, then DNS Rules in list order, then route-derived DNS targets and FakeDNS fallback. Evaluate continues; matching final actions stop processing.", style = MaterialTheme.typography.bodyMedium)
                        if (!remote) Text("Remote DNS rules are paused in Direct Only mode.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        if (!ready && error == null) CircularProgressIndicator()
                        Button(onClick = { session.openRule(baseline, Rule()) }, enabled = ready && !busy && rules.size < 256,
                            modifier = Modifier.fillMaxWidth()) { Text("+ Add DNS rule") }
                        OutlinedButton(onClick = { copyPicker = true }, enabled = ready && !busy && rules.size < 256 && routingSources.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()) { Text("Copy domains from Routing Rule") }
                        if (ipContext) {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("DNS by destination IP", style = MaterialTheme.typography.titleMedium)
                                    Text(ipName, style = MaterialTheme.typography.bodyMedium)
                                    Text(ipInput, style = MaterialTheme.typography.bodySmall, maxLines = 5)
                                    val pair = ipLookup?.getOrNull()
                                    Text(when {
                                        ipLookup?.isFailure == true -> ipLookup.exceptionOrNull()?.message.orEmpty()
                                        pair != null -> "A DNS template already exists for this rule."
                                        ipContextValid -> "No template created. DNS rules are optional; IP routing still works without them."
                                        else -> "IP response matching requires the original routing profile."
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
                                        Text(if (pair != null) "Edit template" else "Create template")
                                    }
                                }
                            }
                        }
                        if (ready && rules.isEmpty()) Text("No explicit rules. Automatic DNS routing is unchanged.")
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
                                            Text("Response GeoIP: ${geoIp.joinToString()}", style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                            if (geoIp.any { it !in installedGeoIp }) Text("Missing GeoIP SRS", color = MaterialTheme.colorScheme.error)
                                        }
                                        if (rule.domains.isNotBlank()) Text(rule.domains, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                        if (sets.isNotEmpty()) {
                                            Text("Geosite SRS: ${sets.size}", style = MaterialTheme.typography.bodySmall)
                                            if (sets.any { it !in installedSrs }) Text("Missing SRS assets", color = MaterialTheme.colorScheme.error)
                                        }
                                        if (rule.domains.isBlank() && sets.isEmpty()) Text("No domain restriction", style = MaterialTheme.typography.bodySmall)
                                        val actionLabel = when (ManagedDnsRules.operation(rule)) {
                                            "evaluate" -> "Evaluate · ${ManagedDnsRules.targetLabel(rule.target)}"
                                            "respond" -> "Respond"
                                            else -> ManagedDnsRules.targetLabel(rule.target)
                                        }
                                        Text(actionLabel + if (rule.queries.isBlank()) "" else " · " + rule.queries)
                                        rules.firstOrNull { it.id == ManagedDnsRules.responseId(rule) }?.let {
                                            Text("Match response: ${it.name}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        ManagedDnsRules.tuningSummary(rule).takeIf { it.isNotEmpty() }?.let {
                                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        plan.paused[rule.id]?.let {
                                            Text("Paused: ${it.message}", color = MaterialTheme.colorScheme.error)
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
                                    TextButton(enabled = !busy, onClick = { session.openRule(baseline, rule) }) { Text("Edit") }
                                    TextButton(enabled = !busy, onClick = { deleting = rule }) { Text("Delete") }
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
            }
            fun choices(current: String, original: String?) = available + ManagedDnsRules.targets
                .filter { (tag, _) -> tag == current && tag == original && available.none { it.first == tag } }
                .map { (tag, label) -> tag to "$label (paused)" }
            AlertDialog(onDismissRequest = { if (!busy) ipWizard = null },
                title = { Text("DNS by destination IP") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(input, style = MaterialTheme.typography.bodySmall)
                        Choice("Evaluate DNS", initialTarget, choices(initialTarget, existing?.first()?.target).filter { it.first != "block" }) { initialTarget = it }
                        Choice("DNS on IP match", matchedTarget, choices(matchedTarget, existing?.last()?.target)) { matchedTarget = it }
                        Text(if (existing != null) "Updates the existing DNS rules in place. Their order, IDs and other settings are preserved."
                            else "Creates two independent DNS rules for A/AAAA queries, after existing explicit DNS rules. On mismatch, normal DNS processing continues. Matching queries may require a second lookup. The traffic rule is unchanged; edits to it are not synced.")
                        (lookup.exceptionOrNull()?.message ?: wizardError ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = { TextButton(enabled = !busy && draft.baseline === baseline && lookup.isSuccess && (existing != null || rules.size <= 254), onClick = {
                    try {
                        if (editorState.loaded !== draft.baseline || session.ipWizard.value !== draft) return@TextButton
                        val next = ManagedDnsRules.saveDestinationIp(rules, name, input, initialTarget, matchedTarget)
                        val pair = requireNotNull(ManagedDnsRules.existingDestinationIpPair(next, name, input))
                        val missing = pair.flatMap { ManagedDnsRules.responseRuleSets(it) }.filterNot { it in installedGeoIp }
                        require(missing.isEmpty()) { "Install missing GeoIP SRS in Assets: ${missing.joinToString()}" }
                        wizardError = null
                        save(next)
                    } catch (e: Exception) { wizardError = e.message ?: "Invalid IP rule" }
                }) { Text(if (existing != null) "Save DNS rules" else "Create DNS rules") } },
                dismissButton = { TextButton(enabled = !busy, onClick = { ipWizard = null }) { Text("Cancel") } })
        }
        if (copyPicker) {
            AlertDialog(onDismissRequest = { copyPicker = false }, title = { Text("Copy domain conditions") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Copies domains and Geosite SRS only. IP, app, transport, logical mode and outbound are not copied. Review the new rule before saving.")
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        itemsIndexed(routingSources) { _, (name, domains) ->
                            TextButton(onClick = {
                                try {
                                    session.openRule(baseline, ManagedDnsRules.copyDomainConditions(name, domains))
                                    copyPicker = false; error = null
                                } catch (e: Exception) { error = e.message ?: "Cannot copy domains"; copyPicker = false }
                            }, modifier = Modifier.fillMaxWidth()) { Text(name) }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { copyPicker = false }) { Text("Cancel") } })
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
                title = { Text("Delete ${rule.name}?") },
                text = { Text(error ?: "Rules that reference this Evaluate must be removed or changed first.") },
                confirmButton = { TextButton(enabled = !busy, onClick = { save(rules.filter { it.id != rule.id }) }) { Text("Delete") } },
                dismissButton = { TextButton(enabled = !busy, onClick = { deleting = null }) { Text("Cancel") } })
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
        AlertDialog(onDismissRequest = onDismiss, title = { Text("DNS Rule") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Rule name") }, singleLine = true)
                OutlinedTextField(domains, { domains = it }, label = { Text("Domains") },
                    supportingText = { Text("One per line or comma-separated. Prefixes: full:, domain:, regexp:, keyword:") })
                OutlinedButton(onClick = { srsPicker = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Select Geosite SRS · ${selectedSrs.size}")
                }
                if (selectedSrs.isNotEmpty()) Text(selectedSrs.sorted().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                val missing = selectedSrs.filterNot { it in installedSrs }
                if (missing.isNotEmpty()) Text("Missing SRS: ${missing.joinToString()}. Install in Assets before use.", color = MaterialTheme.colorScheme.error)
                Text("Domain match (unprefixed entries)")
                Row {
                    FilterChip(selected = match == "suffix", onClick = { match = "suffix" }, label = { Text("Suffix") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = match == "exact", onClick = { match = "exact" }, label = { Text("Exact") })
                }
                OutlinedTextField(queries, { queries = it }, label = { Text("Query types (optional)") },
                    supportingText = { Text("A, AAAA, HTTPS, TXT, MX…") })
                if (responseFrom.isEmpty() && operation != "respond") {
                    val policy = com.niefigger.hub.fmt.LogicalRulePolicy
                    Choice("Match logic", logicalMode, policy.modes.zip(policy.labels)) { logicalMode = it }
                    if (logicalMode.isNotEmpty()) Text("Combine domains and query types. NOT negates the AND group.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Choice("Action", operation, listOf("route" to "Route / Block", "evaluate" to "Evaluate", "respond" to "Respond")) {
                    operation = it
                    if (it == "respond") logicalMode = ""
                    if (it == "evaluate") {
                        responseFrom = ""; responseCode = ""; responseIp = ""; responseCidrs = ""; responseSrs = emptySet()
                        if (target == "block") target = "dns-direct"
                    }
                }
                if (operation != "respond") {
                    val servers = ManagedDnsRules.targets.filter { operation == "route" || it.first != "block" }
                        .map { if (it.first == "dns-bootstrap" && !bootstrapAvailable) it.first to "Bootstrap DNS (not configured)" else it }
                    Choice("DNS target", target, servers) { target = it }
                    if (target == "dns-local") Text(
                        if (DataStore.serviceMode == com.niefigger.hub.Key.MODE_VPN)
                            "Uses the Android system resolver; Private DNS or network settings may affect the upstream."
                        else "Bundled ROOT on Android 10+ uses physical network DNS. Active or strict Android Private DNS pauses it; external cores may behave differently.",
                        style = MaterialTheme.typography.bodySmall)
                    if (target == "dns-bootstrap" && !bootstrapAvailable) Text("Paused until a separate Bootstrap DNS is configured.", style = MaterialTheme.typography.bodySmall)
                }
                if (operation == "evaluate") Text("Query the server and retain its response for later rules.")
                else {
                    val refs = evaluations.map { it.id to (it.name + if (it.enabled) "" else " (disabled)") }
                    Choice("Match response", responseFrom, listOf("" to "None") + refs) {
                        responseFrom = it
                        if (it.isNotEmpty()) logicalMode = ""
                        if (it.isEmpty()) { responseCode = ""; responseIp = ""; responseCidrs = ""; responseSrs = emptySet() }
                    }
                    if (responseFrom.isNotEmpty()) {
                        Choice("Response code", responseCode, listOf("" to "Any") + ManagedDnsRules.responseCodes.map { it to it }) { responseCode = it }
                        Choice("Response IP", responseIp, listOf("" to "IP / CIDR / GeoIP filter", "any" to "Contains an IP", "private" to "Private IP")) {
                            responseIp = it
                            if (it.isNotEmpty()) { responseCidrs = ""; responseSrs = emptySet() }
                        }
                        Text("For response IP filters, put domain and Geosite conditions in the preceding Evaluate rule.",
                            style = MaterialTheme.typography.bodySmall)
                        if (responseIp.isEmpty()) {
                            OutlinedTextField(responseCidrs, { responseCidrs = it },
                                label = { Text("Response IP / CIDR (optional)") },
                                supportingText = { Text("IPv4 or IPv6, one per line or comma-separated") })
                            OutlinedButton(onClick = { geoIpPicker = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Select response GeoIP · ${responseSrs.size}")
                            }
                            if (responseSrs.isNotEmpty()) Text(responseSrs.sorted().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                            val missingGeoIp = responseSrs.filterNot { it in installedGeoIp }
                            if (missingGeoIp.isNotEmpty()) Text("Missing GeoIP SRS: ${missingGeoIp.joinToString()}", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (operation == "respond") Text("Return the selected Evaluate response. No new DNS request.")
                }
                if (performsQuery) {
                    TextButton(onClick = { advanced = !advanced }) {
                        Text(if (advanced) "Hide query options" else "Advanced query options")
                    }
                    if (advanced) {
                        Choice("Query timeout", queryTimeout, listOf("" to "Global default") +
                            ManagedDnsRules.queryTimeouts.map { it to it }) { queryTimeout = it }
                        OutlinedTextField(rewriteTtl, { rewriteTtl = it }, label = { Text("Rewrite TTL (seconds)") },
                            singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                            supportingText = { Text("Empty: preserve server TTL. 0: advertise zero TTL.") })
                        Choice("DNS cache", cacheMode, listOf("" to "Global default", "no_optimistic" to "Disable optimistic cache",
                            "no_cache" to "Disable cache")) { cacheMode = it }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Remove EDNS Client Subnet")
                                Text("Suppress client subnet in outgoing DNS requests", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = removeClientSubnet, onCheckedChange = { removeClientSubnet = it })
                        }
                    }
                } else if (operation == "respond") {
                    Text("Query options belong to the referenced Evaluate rule.", style = MaterialTheme.typography.bodySmall)
                }
                (error ?: saveError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(enabled = !busy, onClick = {
                try {
                    val ttl = if (performsQuery && rewriteTtl.isNotBlank()) {
                        requireNotNull(rewriteTtl.trim().toLongOrNull()) { "TTL must be an integer" }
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
                } catch (e: Exception) { error = e.message ?: "Invalid DNS rule" }
            }) { Text("Save") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } })
        if (srsPicker) {
            SrsPicker("Geosite SRS", installedSrs, selectedSrs, { srsPicker = false }) {
                selectedSrs = it; srsPicker = false
            }
        }
        if (geoIpPicker) {
            SrsPicker("Response GeoIP", installedGeoIp, responseSrs, { geoIpPicker = false }) {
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
                OutlinedTextField(search, { search = it }, singleLine = true, label = { Text("Search") })
                if (entries.isEmpty()) Text("No matching installed sets. Install them in Assets.")
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(entries, key = { it }) { tag ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = tag in selected, onCheckedChange = { checked ->
                                selected = if (checked) selected + tag else selected - tag
                            })
                            Text(tag + if (tag !in installed) " (missing)" else "")
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { apply(selected) }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
    }

    @Composable private fun Choice(label: String, selected: String, options: List<Pair<String, String>>, change: (String) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Box {
                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(options.firstOrNull { it.first == selected }?.second ?: "Select")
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
