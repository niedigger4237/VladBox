package com.niefigger.hub.ui.dashboard

import android.content.Context
import androidx.compose.ui.platform.LocalContext
import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class DashboardRule(val type: String, val payload: String, val target: String, val order: Int = 0)

@Composable
internal fun DashboardRulesTab(connected: Boolean, rules: List<DashboardRule> = emptyList(), status: String? = null, search: DashboardTabState.Search) {
    val context = LocalContext.current
    val query = search.query
    val searchOpen = search.open
    var detail by remember(connected, rules) { mutableStateOf<DashboardRule?>(null) }
    val colors = MaterialTheme.colorScheme
    detail?.let { rule ->
        AlertDialog(onDismissRequest = { detail = null },
            title = { Text("#${rule.order} · ${ruleLabel(rule, context)}") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ui_type) + rule.type)
                    Text(stringResource(R.string.ui_conditions) + rule.payload.ifBlank { stringResource(R.string.ui_no_conditions_reported) })
                    Text(stringResource(R.string.ui_action) + ruleAction(rule.target, context))
                    Text(stringResource(R.string.ui_core_action) + rule.target.ifBlank { "—" })
                }
            }, confirmButton = { TextButton(onClick = { detail = null }) { Text(stringResource(R.string.ui_close)) } })
    }
    val filtered = remember(rules, query, context) {
        rules.filter { "${it.order} ${ruleLabel(it, context)} ${DashboardRulePolicy.label(it.type, it.payload)} ${it.type} ${it.payload} ${ruleAction(it.target, context)} ${DashboardRulePolicy.action(it.target).label} ${it.target}".contains(query, ignoreCase = true) }
    }
    Card(Modifier.fillMaxSize(), shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant.copy(alpha = .45f))) {
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_routing_rules) + if (rules.isNotEmpty()) " (${rules.size})" else "",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { search.changeOpen(!searchOpen) }) {
                    Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_search), contentDescription = stringResource(R.string.ui_search_rules))
                }
            }
            if (searchOpen) {
                OutlinedTextField(query, { search.changeQuery(it) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.ui_search_rules)) })
            }
            if (filtered.isEmpty()) {
                Text(if (!connected) stringResource(R.string.ui_service_is_not_running) else if (rules.isEmpty()) status ?: stringResource(R.string.ui_no_routing_rules_returned) else stringResource(R.string.ui_no_matching_rules),
                    Modifier.padding(vertical = 12.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.ui_core_routing_rules_evaluation_order), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            if (filtered.isEmpty()) Spacer(Modifier.weight(1f))
            else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = rememberDashboardListState(search.listState),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
              itemsIndexed(filtered, key = { index, rule -> if (rule.order > 0) rule.order else -index - 1 }) { _, rule ->
                OutlinedCard(Modifier.fillMaxWidth().clickable { detail = rule }, border = androidx.compose.foundation.BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = .55f)), shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceVariant.copy(alpha = .35f))) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RuleTypeIcon(DashboardRulePolicy.label(rule.type, rule.payload))
                        Column(Modifier.weight(1f)) {
                            Text((if (rule.order > 0) "#${rule.order} · " else "") + ruleLabel(rule, context), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(rule.payload.ifBlank { if (DashboardRulePolicy.isFinal(rule.type)) stringResource(R.string.ui_all_remaining_traffic) else "—" }, style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_arrow_forward), contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                        val targetColor = when (DashboardRulePolicy.action(rule.target).kind) {
                            DashboardRulePolicy.Kind.DIRECT -> Color(0xFF81D99A)
                            DashboardRulePolicy.Kind.BLOCK -> colors.error
                            DashboardRulePolicy.Kind.OTHER -> colors.onSurfaceVariant
                            else -> colors.primary
                        }
                        Surface(shape = RoundedCornerShape(20.dp), color = targetColor.copy(alpha = .15f)) {
                            Text(ruleAction(rule.target, context), Modifier.padding(horizontal = 7.dp, vertical = 3.dp).widthIn(max = 100.dp), color = targetColor,
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
              }
            }
        }
    }
}

@Composable
private fun RuleTypeIcon(type: String) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    val normalized = type.uppercase(java.util.Locale.ROOT)
    val symbol = when {
        normalized.contains("IP") -> com.niefigger.hub.R.drawable.ic_dash_symbol_lan
        normalized.contains("PROTOCOL") || normalized.contains("PORT") -> com.niefigger.hub.R.drawable.ic_dash_symbol_dns
        normalized.contains("RULE SET") -> com.niefigger.hub.R.drawable.ic_dash_symbol_folder
        normalized.contains("INBOUND") -> com.niefigger.hub.R.drawable.ic_dash_symbol_shield
        else -> null
    }
    if (symbol != null) {
        Icon(androidx.compose.ui.res.painterResource(symbol), contentDescription = null, modifier = Modifier.size(24.dp), tint = tint)
    } else if (normalized == "MATCH" || normalized == "FINAL") {
        Text("{}", Modifier.width(24.dp), color = tint, style = MaterialTheme.typography.titleMedium)
    } else {
        Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_public), contentDescription = null, modifier = Modifier.size(24.dp), tint = tint)
    }
}


@Composable
internal fun DashboardLiveRules(connected: Boolean, sessionId: Long, cache: DashboardSessionCache,
    search: DashboardTabState.Search,
    service: () -> com.niefigger.hub.aidl.IHubService?) {
    var rules by remember(connected) { mutableStateOf(emptyList<DashboardRule>()) }
    val loadingLabel = stringResource(R.string.ui_loading)
    val unavailableLabel = stringResource(R.string.ui_rules_unavailable_from_local_api)
    var status by remember(connected, loadingLabel) { mutableStateOf<String?>(loadingLabel) }
    LaunchedEffect(connected) {
        if (!connected) return@LaunchedEffect
        var retryMs = 5000L
        while (true) {
            try {
                val cached = cache.rules(sessionId, android.os.SystemClock.elapsedRealtime())
                rules = dashboardSessionRead(service, sessionId) {
                    if (cached != null) return@dashboardSessionRead cached.value
                    val response = dashboardGet("rules")
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        // Go encodes an empty nil slice as JSON null.
                        check(response.has("rules")) { "Missing rules snapshot" }
                        val array = response.optJSONArray("rules")
                        if (array == null) {
                            check(response.isNull("rules")) { "Invalid rules snapshot" }
                            emptyList()
                        } else (0 until array.length()).mapNotNull { index ->
                            val item = array.optJSONObject(index) ?: return@mapNotNull null
                            DashboardRule(item.optString("type"), item.optString("payload"), item.optString("proxy"), index + 1)
                        }
                    }
                }
                status = null
                val now = android.os.SystemClock.elapsedRealtime()
                if (cached == null) cache.putRules(sessionId, now, rules)
                retryMs = ((cached?.expiresAt ?: (now + DashboardSessionCache.TTL_MS)) - now).coerceAtLeast(1L)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never leave old rules visible after a possible session change.
                cache.invalidateRules(sessionId)
                rules = emptyList()
                status = unavailableLabel
                retryMs = (retryMs * 2).coerceIn(5000L, 30000L)
            }
            kotlinx.coroutines.delay(retryMs)
        }
    }
    DashboardRulesTab(connected, rules, status, search)
}

private fun ruleLabel(rule: DashboardRule, context: Context): String =
    DashboardRulePolicy.label(rule.type, rule.payload, context::dashboardRuleLabel)

private fun ruleAction(target: String, context: Context): String =
    DashboardRulePolicy.action(target, context::dashboardRuleLabel).label

private fun Context.dashboardRuleLabel(label: String): String {
    val resource = when (label) {
        "Network" -> R.string.network
        "Protocol" -> R.string.protocol
        "Destination port" -> R.string.dashboard_rule_destination_port
        "Destination port range" -> R.string.dashboard_rule_destination_port_range
        "Source port" -> R.string.dashboard_rule_source_port
        "Source port range" -> R.string.dashboard_rule_source_port_range
        "Private destination IP" -> R.string.dashboard_rule_private_destination_ip
        "Private source IP" -> R.string.dashboard_rule_private_source_ip
        "Source IP CIDR" -> R.string.dashboard_rule_source_ip_cidr
        "Destination IP CIDR" -> R.string.dashboard_rule_destination_ip_cidr
        "IP version" -> R.string.editor_ip_version
        "Rule set (SRS)" -> R.string.dashboard_rule_rule_set_srs
        "Domain suffix" -> R.string.dashboard_rule_domain_suffix
        "Domain keyword" -> R.string.dashboard_rule_domain_keyword
        "Domain regex" -> R.string.dashboard_rule_domain_regex
        "Domain" -> R.string.generator_domain
        "Application" -> R.string.dashboard_rule_application
        "Clash mode" -> R.string.dashboard_rule_clash_mode
        "Network type" -> R.string.dashboard_rule_network_type
        "Authenticated user" -> R.string.dashboard_rule_authenticated_user
        "Inverted logical rule" -> R.string.dashboard_rule_inverted_logical_rule
        "Logical rule" -> R.string.dashboard_rule_logical_rule
        "Inverted rule" -> R.string.dashboard_rule_inverted_rule
        "Unconditional rule" -> R.string.dashboard_rule_unconditional_rule
        "Routing rule" -> R.string.dashboard_rule_routing_rule
        "Final" -> R.string.dashboard_rule_final
        "Bypass action" -> R.string.dashboard_rule_bypass_action
        "Reject" -> R.string.dashboard_rule_reject
        "DNS Hijack" -> R.string.dashboard_rule_dns_hijack
        "DNS Resolve" -> R.string.dashboard_rule_dns_resolve
        "Sniff" -> R.string.dashboard_rule_sniff
        "Route options" -> R.string.dashboard_rule_route_options
        else -> return label
    }
    return getString(resource)
}
