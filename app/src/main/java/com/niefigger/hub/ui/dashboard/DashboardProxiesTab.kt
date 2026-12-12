package com.niefigger.hub.ui.dashboard

import androidx.compose.ui.res.pluralStringResource
import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal data class DashboardProxyNode(val name: String, val delay: Int? = null, val countryCode: String? = null, val displayName: String = name, val protocol: String? = null, val historyKey: String = "", val failed: Boolean = false)
internal data class DashboardProxyGroup(val name: String, val type: String, val selected: String, val nodes: List<DashboardProxyNode>, val synthetic: Boolean = false,
    val autoSelect: com.niefigger.hub.ui.profile.AutoSelectLiveFrame? = null,
    val autoStrategy: String? = null,
    val autoObserver: String? = null,
) {
    val isAutoSelect: Boolean get() = type.equals("AutoSelect", true)
    val label: String get() = if (synthetic) "All outbounds" else name
}

internal data class DashboardDelayFailure(val group: String, val count: Int)

@Composable
internal fun DashboardProxiesTab(
    connected: Boolean,
    tabs: DashboardTabState,
    modifier: Modifier = Modifier,
    groups: List<DashboardProxyGroup> = emptyList(),
    onSelect: ((String, String) -> Unit)? = null,
    onTest: ((String) -> Unit)? = null,
    delayFailure: DashboardDelayFailure? = null,
) {
    val selectedGroup = tabs.selectedGroup
    var expanded by remember { mutableStateOf(false) }
    val group = groups.firstOrNull { it.name == selectedGroup } ?: groups.firstOrNull()
    val colors = MaterialTheme.colorScheme
    Card(modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant.copy(alpha = .45f))) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.ui_proxy_groups), style = MaterialTheme.typography.titleMedium)
            OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = .55f)), colors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceVariant.copy(alpha = .35f))) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_public), contentDescription = null, modifier = Modifier.size(20.dp), tint = colors.primary)
                            Text(group?.let { if (it.synthetic) stringResource(R.string.ui_all_outbounds) else it.name } ?: stringResource(R.string.ui_no_proxy_groups), style = MaterialTheme.typography.titleSmall)
                        }
                        Text(group?.let { when { it.synthetic -> stringResource(R.string.ui_read_only_outbound_overview); it.isAutoSelect -> stringResource(R.string.auto_select_profile_summary); it.type.equals("URLTest", true) -> stringResource(R.string.ui_automatic_server_selection); it.type.equals("Fallback", true) -> stringResource(R.string.ui_automatic_failover); else -> stringResource(R.string.ui_proxy_group) } }
                            ?: if (connected) stringResource(R.string.ui_proxy_data_unavailable) else stringResource(R.string.ui_service_is_not_running),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (group != null) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text((if (group.synthetic) stringResource(R.string.ui_all) else if (group.isAutoSelect || group.type.equals("URLTest", true) || group.type.equals("Fallback", true)) stringResource(R.string.ui_auto) else group.type) + " ▾") }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                groups.forEach { item ->
                                    DropdownMenuItem(text = { Text(if (item.synthetic) stringResource(R.string.ui_all_outbounds) else item.name) }, onClick = { tabs.selectedGroup = item.name; expanded = false })
                                }
                            }
                        }
                        if (!group.isAutoSelect) ProxyDelay(group.nodes.firstOrNull { it.name == group.selected }?.delay, showLightning = true,
                            failed = group.nodes.firstOrNull { it.name == group.selected }?.failed == true)
                        }
                    }
                }
            }
            if (group?.isAutoSelect == true) {
                val frame = group.autoSelect
                group.autoStrategy?.let { Text(stringResource(R.string.auto_select_strategy, it)) }
                group.autoObserver?.let {
                    Text(stringResource(R.string.auto_select_observer, when (it) {
                        "observatory" -> "Observatory"
                        "burstObservatory" -> "Burst Observatory"
                        else -> stringResource(R.string.auto_select_observer_none)
                    }))
                }
                if (frame != null) {
                    Text(stringResource(R.string.auto_select_live_state,
                        stringResource(com.niefigger.hub.ui.profile.liveStateLabel(frame.state))))
                    Text(stringResource(R.string.auto_select_pool_counts, frame.tcpCount, frame.udpCount))
                } else Text(stringResource(R.string.auto_select_live_unavailable))
                Text(stringResource(R.string.auto_select_manual_separate), style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(group?.let { stringResource(R.string.dashboard_servers_group, if (it.synthetic) stringResource(R.string.ui_all_outbounds) else it.name) } ?: stringResource(R.string.ui_servers), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { group?.let { onTest?.invoke(it.name) } }, enabled = connected && group != null && DashboardProxyPolicy.manualTargets(group, groups).isNotEmpty() && onTest != null) {
                    Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_refresh), contentDescription = stringResource(R.string.ui_test_server_latency))
                }
            }
            delayFailure?.takeIf { it.group == group?.name }?.let { failure ->
                Text(pluralStringResource(R.plurals.dashboard_delay_test_failed, failure.count, failure.count),
                    color = colors.error)
            }
            if (group == null || group.nodes.isEmpty()) {
                Text(stringResource(R.string.ui_no_servers_available), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            } else {
                OutlinedCard(Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    val position = remember(group.name, tabs) { tabs.proxyList(group.name) }
                    val listState = rememberDashboardListState(position)
                    LazyColumn(Modifier.fillMaxSize(), state = listState) {
                        itemsIndexed(group.nodes, key = { _, node -> node.name }) { index, node ->
                            val active = !group.isAutoSelect && node.name == group.selected
                            val observation = group.autoSelect?.members?.getOrNull(index)
                            Surface(color = if (active) colors.secondaryContainer else Color.Transparent,
                                shape = RoundedCornerShape(10.dp),
                                border = if (active) BorderStroke(1.dp, colors.primary.copy(alpha = .5f)) else null) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 32.dp)
                                    .selectable(selected = active, enabled = connected && onSelect != null && !group.synthetic && group.type.equals("Selector", true),
                                        role = Role.RadioButton, onClick = { onSelect?.invoke(group.name, node.name) })
                                    .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (!group.isAutoSelect) androidx.compose.foundation.Canvas(Modifier.size(18.dp)) {
                                        drawCircle(if (active) colors.primary else colors.outline, radius = size.minDimension / 2 - 1.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                                        if (active) drawCircle(colors.primary, radius = size.minDimension / 4)
                                    }
                                    val flag = proxyFlag(node.countryCode)
                                    if (flag.isNotEmpty() && !node.displayName.startsWith(flag)) Text(flag)
                                    Column(Modifier.weight(1f)) {
                                        Text(if (group.isAutoSelect) stringResource(R.string.auto_select_member_index, index + 1) else node.displayName,
                                            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        node.protocol?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
                                        observation?.let {
                                            Text(stringResource(com.niefigger.hub.ui.profile.liveStateLabel(it.state)), style = MaterialTheme.typography.labelSmall)
                                            it.delayMs?.let { ms -> Text(stringResource(R.string.auto_select_delay_ms, ms)) }
                                            if (it.tcp || it.udp) Text(stringResource(R.string.auto_select_pool_member,
                                                listOfNotNull("TCP".takeIf { _ -> it.tcp }, "UDP".takeIf { _ -> it.udp }).joinToString(" / ")),
                                                style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    if (group.isAutoSelect) {
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(stringResource(R.string.auto_select_manual_test), style = MaterialTheme.typography.labelSmall)
                                            ProxyDelay(node.delay, failed = node.failed)
                                        }
                                    } else ProxyDelay(node.delay, failed = node.failed)
                                }
                            }
                            if (index < group.nodes.lastIndex) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .5f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyDelay(delay: Int?, showLightning: Boolean = false, failed: Boolean = false) {
    val tint = when {
        failed -> MaterialTheme.colorScheme.error
        delay == null || delay <= 0 -> MaterialTheme.colorScheme.onSurfaceVariant
        delay < 100 -> Color(0xFF81D99A)
        delay < 200 -> Color(0xFFE5B85C)
        else -> MaterialTheme.colorScheme.error
    }
    Surface(color = tint.copy(alpha = .18f), shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.defaultMinSize(minWidth = if (showLightning) 64.dp else 52.dp, minHeight = 24.dp).padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)) {
            if (showLightning && delay != null && delay > 0) Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_bolt), contentDescription = null, modifier = Modifier.size(14.dp), tint = tint)
            Text(if (failed) stringResource(R.string.ui_failed) else if (delay != null && delay > 0) "$delay ms" else "—", color = tint, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1, softWrap = false)
        }
    }
}

private fun proxyFlag(countryCode: String?): String {
    val code = countryCode?.uppercase(java.util.Locale.ROOT) ?: return ""
    if (code.length != 2 || code.any { it !in 'A'..'Z' }) return ""
    return code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
}


@Composable
internal fun DashboardLiveProxies(connected: Boolean, expectedSession: Long, cache: DashboardSessionCache, tabs: DashboardTabState, service: () -> com.niefigger.hub.aidl.IHubService?) {
    var groups by remember(connected) { mutableStateOf(emptyList<DashboardProxyGroup>()) }
    var error by remember(connected) { mutableStateOf<Int?>(null) }
    var delayFailure by remember(connected, expectedSession) { mutableStateOf<DashboardDelayFailure?>(null) }
    var busy by remember(connected) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val refreshLock = remember { kotlinx.coroutines.sync.Mutex() }
    var displayedSessionId by remember(connected) { mutableLongStateOf(0L) }
    var outcomes by remember(connected) { mutableStateOf(emptyMap<String, DashboardProxyPolicy.Outcome>()) }
    suspend fun refresh() {
        refreshLock.lock()
        try {
        val binder = service() ?: error("Service unavailable")
        val sessionId = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { binder.selectorSessionId }
        check(sessionId != 0L && sessionId == expectedSession) { "Service session changed" }
        val cachedMetadata = cache.profiles(sessionId)
        val metadataSnapshot = cachedMetadata ?: run {
            val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                binder.getDashboardProfiles(sessionId)
            }
            check(snapshot.isNotBlank()) { "Service session changed" }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                org.json.JSONObject(snapshot)
            }
        }
        val outcomeSnapshot = outcomes
        val response = dashboardGet("proxies")
        val needTypes = cache.types(sessionId, android.os.SystemClock.elapsedRealtime()) == null
        val (refreshed, types) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            DashboardProxyPolicy.snapshot(response, metadataSnapshot, outcomeSnapshot) to
                if (needTypes) dashboardOutboundTypes(response) else null
        }
        val confirmedSession = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { binder.selectorSessionId }
        check(service() === binder && confirmedSession == sessionId) { "Service session changed" }
        if (cachedMetadata == null) cache.putProfiles(sessionId, metadataSnapshot)
        types?.let { cache.putTypes(sessionId, android.os.SystemClock.elapsedRealtime(), it) }
        outcomes = refreshed.outcomes
        displayedSessionId = sessionId
        groups = refreshed.groups
        } finally { refreshLock.unlock() }
    }
    LaunchedEffect(connected, busy) {
        // A user operation owns the refresh until it completes; cancel the
        // polling read instead of stacking it behind the operation.
        if (!connected || busy) return@LaunchedEffect
        var retryMs = 5000L
        while (true) {
            try { refresh(); error = null; retryMs = 5000L }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                displayedSessionId = 0L
                cache.invalidateProfiles(expectedSession)
                cache.invalidateTypes(expectedSession)
                outcomes = emptyMap()
                groups = emptyList()
                delayFailure = null
                error = R.string.dashboard_proxy_refresh_failed
                retryMs = (retryMs * 2).coerceAtMost(30000L)
            }
            kotlinx.coroutines.delay(retryMs)
        }
    }
    fun action(refreshAfter: Boolean = true, block: suspend () -> Unit) {
        if (busy || !connected) return
        busy = true
        delayFailure = null
        scope.launch {
            try { block(); if (refreshAfter) refresh(); error = null }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = R.string.dashboard_proxy_operation_failed }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
    DashboardProxiesTab(connected, tabs, modifier = Modifier.weight(1f), groups = groups, delayFailure = delayFailure,
        onSelect = if (busy || displayedSessionId == 0L) null else { group, node ->
            val sessionId = displayedSessionId
            action(refreshAfter = false) {
                val binder = service() ?: error("Service unavailable")
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    binder.selectManagedOutbound(sessionId, group, node)
                }
                when (result) {
                    0 -> {
                        // Custom/raw selector groups have no application profile mapping.
                        check(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            binder.selectorSessionId == sessionId
                        }) { "Service session changed" }
                        dashboardRequest("proxies/" + android.net.Uri.encode(group), "PUT", org.json.JSONObject().put("name", node))
                        refresh()
                    }
                    1 -> refresh()
                    2 -> {
                        displayedSessionId = 0L
                        groups = emptyList()
                        outcomes = emptyMap()
                    } // Wait for the new ROOT/VPN session; never show an optimistic selection.
                    else -> {
                        displayedSessionId = 0L
                        refresh()
                        error("Selector rejected")
                    }
                }
            }
        },
        onTest = if (busy || displayedSessionId == 0L) null else { group ->
            val sessionId = displayedSessionId
            action(refreshAfter = false) {
                val binder = service() ?: error("Service unavailable")
                suspend fun verifySession() {
                    check(service() === binder && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        binder.selectorSessionId == sessionId
                    }) { "Service session changed" }
                }
                verifySession()
                val testedGroup = groups.firstOrNull { it.name == group } ?: error("Proxy group unavailable")
                val tags = DashboardProxyPolicy.manualTargets(testedGroup, groups)
                if (tags.isEmpty()) return@action
                val results = if (testedGroup.synthetic || testedGroup.isAutoSelect ||
                    tags.size != testedGroup.nodes.map { it.name }.distinct().size) {
                    // Address concrete outbounds only; no draw from Auto Select,
                    // no observer mutation, and no group test including its logical tag.
                    com.niefigger.hub.bg.proto.clashOutboundDelays(tags, verifySession = { verifySession() })
                } else {
                    com.niefigger.hub.bg.proto.clashGroupDelay(group, tags)
                }
                verifySession()
                // Refresh real history/selection from the core, then apply this test's result.
                refresh()
                verifySession()
                check(displayedSessionId == sessionId) { "Service session changed" }
                val snapshot = DashboardProxyPolicy.Snapshot(groups, outcomes)
                val updated = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    DashboardProxyPolicy.applyTestResults(snapshot, tags.toHashSet(), results)
                }
                verifySession()
                outcomes = updated.outcomes
                groups = updated.groups
                val failed = tags.count { it !in results }
                if (failed > 0) delayFailure = DashboardDelayFailure(group, failed)
            }
        })
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
}
