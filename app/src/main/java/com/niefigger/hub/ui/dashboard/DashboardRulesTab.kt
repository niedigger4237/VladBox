package com.niefigger.hub.ui.dashboard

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
    val query = search.query
    val searchOpen = search.open
    var detail by remember(connected, rules) { mutableStateOf<DashboardRule?>(null) }
    val colors = MaterialTheme.colorScheme
    detail?.let { rule ->
        AlertDialog(onDismissRequest = { detail = null },
            title = { Text("#${rule.order} · ${ruleLabel(rule)}") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ui_type) + rule.type)
                    Text(stringResource(R.string.ui_conditions) + rule.payload.ifBlank { stringResource(R.string.ui_no_conditions_reported) })
                    Text(stringResource(R.string.ui_action) + ruleAction(rule.target))
                    Text(stringResource(R.string.ui_core_action) + rule.target.ifBlank { "—" })
                }
            }, confirmButton = { TextButton(onClick = { detail = null }) { Text(stringResource(R.string.ui_close)) } })
    }
    val filtered = remember(rules, query) {
        rules.filter { "${it.order} ${ruleLabel(it)} ${it.type} ${it.payload} ${ruleAction(it.target)} ${it.target}".contains(query, ignoreCase = true) }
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
                        RuleTypeIcon(ruleLabel(rule))
                        Column(Modifier.weight(1f)) {
                            Text((if (rule.order > 0) "#${rule.order} · " else "") + ruleLabel(rule), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(rule.payload.ifBlank { if (ruleLabel(rule) == "Final") stringResource(R.string.ui_all_remaining_traffic) else "—" }, style = MaterialTheme.typography.bodySmall,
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
                            Text(ruleAction(rule.target), Modifier.padding(horizontal = 7.dp, vertical = 3.dp).widthIn(max = 100.dp), color = targetColor,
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

private fun ruleLabel(rule: DashboardRule): String = DashboardRulePolicy.label(rule.type, rule.payload)

private fun ruleAction(target: String): String = DashboardRulePolicy.action(target).label
