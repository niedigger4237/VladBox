package com.niefigger.hub.ui.dashboard

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal suspend fun dashboardGet(path: String): JSONObject = dashboardRequest(path)

internal suspend fun dashboardRequest(path: String, method: String = "GET", body: JSONObject? = null): JSONObject =
    kotlinx.coroutines.withTimeoutOrNull(com.niefigger.hub.bg.proto.ClashRequestPolicy.CONTROL_DEADLINE_MS) {
        com.niefigger.hub.bg.proto.clashRequest(path, method, body, readTimeoutMs = 4000)
    } ?: throw java.net.SocketTimeoutException("Local API request timed out")

// Capture the same binder/session for the entire read; do not publish a
// snapshot obtained from a core that restarted while the request was running.
internal suspend fun <T> dashboardSessionRead(
    service: () -> com.niefigger.hub.aidl.IHubService?,
    expectedSession: Long,
    block: suspend () -> T
): T {
    val binder = service() ?: error("Service unavailable")
    suspend fun session() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { binder.selectorSessionId }
    val expected = session()
    check(expected != 0L && expected == expectedSession) { "Service session changed" }
    val result = block()
    check(service() === binder && session() == expected) { "Service session changed" }
    return result
}

private data class DashboardEntry(
    val id: String,
    val title: String,
    val address: String,
    val source: String,
    val network: String,
    val process: String,
    val start: String,
    val chains: List<String>,
    val rule: String,
    val route: DashboardConnectionPolicy.Route,
    val download: Long,
    val upload: Long
) {
    val detail get() = chains.asReversed().joinToString(" → ").ifBlank { rule }
    fun displayTitle(unknownDestination: String) = title.ifBlank { unknownDestination }
    fun searchText(unknownDestination: String) =
        listOf(displayTitle(unknownDestination), address, source, network, process, detail, rule).joinToString(" ")
}

private fun JSONObject.string(key: String): String =
    if (isNull(key)) "" else optString(key).takeUnless { it == "null" }.orEmpty()

private fun dashboardEntries(data: JSONObject, types: Map<String, String>): List<DashboardEntry> {
    val array = data.optJSONArray("connections") ?: return emptyList()
    val entries = ArrayList<DashboardEntry>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val metadata = item.optJSONObject("metadata") ?: JSONObject()
        val host = metadata.string("host").ifBlank { metadata.string("destinationIP") }
        val chains = item.optJSONArray("chains")?.let { tags ->
            (0 until tags.length()).mapNotNull { index -> tags.optString(index).takeIf { it.isNotBlank() && it != "null" } }
        }.orEmpty()
        val address = DashboardConnectionPolicy.address(metadata.string("destinationIP").ifBlank { host }, metadata.string("destinationPort"))
        val source = DashboardConnectionPolicy.address(metadata.string("sourceIP"), metadata.string("sourcePort"))
        val start = item.string("start")
        val id = item.string("id").ifBlank { "legacy:$i:$source:$address:$start" }
        entries.add(DashboardEntry(id, host, address, source,
            metadata.string("network"), metadata.string("processPath"), start, chains, item.string("rule"),
            DashboardConnectionPolicy.route(chains, types), item.optLong("download").coerceAtLeast(0),
            item.optLong("upload").coerceAtLeast(0)))
    }
    return entries.distinctBy { it.id }.sortedWith(compareBy<DashboardEntry> { it.start }.thenBy { it.id })
}

internal fun dashboardOutboundTypes(response: JSONObject): Map<String, String> {
    val proxies = response.optJSONObject("proxies") ?: return emptyMap()
    return proxies.keys().asSequence().mapNotNull { tag ->
        proxies.optJSONObject(tag)?.string("type")?.takeIf { it.isNotBlank() }?.let { tag to it }
    }.toMap()
}

@Composable
internal fun DashboardLiveTab(tab: Int, connected: Boolean, sessionId: Long, cache: DashboardSessionCache,
    tabs: DashboardTabState,
    service: () -> com.niefigger.hub.aidl.IHubService?) {
    val unavailableLabel = stringResource(R.string.ui_local_api_unavailable)
    var entries by remember(tab, connected) { mutableStateOf(emptyList<DashboardEntry>()) }
    var error by remember(tab, connected) { mutableStateOf<String?>(null) }
    var loaded by remember(tab, connected) { mutableStateOf(false) }
    val query = tabs.connections.query
    val searching = tabs.connections.open
    LaunchedEffect(tab, connected) {
        if (!connected) return@LaunchedEffect
        val normalMs = 2000L
        var retryMs = normalMs
        var typesRetryAt = 0L
        while (true) {
            try {
                var fetchedTypes: Map<String, String>? = null
                entries = dashboardSessionRead(service, sessionId) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val cached = cache.types(sessionId, now)
                    val types = if (cached != null) cached.value else if (now >= typesRetryAt) {
                        try {
                            val response = dashboardGet("proxies")
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                dashboardOutboundTypes(response)
                            }.also { fetchedTypes = it }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            typesRetryAt = now + DashboardSessionCache.TTL_MS
                            emptyMap()
                        }
                    } else emptyMap()
                    val response = dashboardGet("connections")
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { dashboardEntries(response, types) }
                }
                fetchedTypes?.let { cache.putTypes(sessionId, android.os.SystemClock.elapsedRealtime(), it) }
                retryMs = normalMs
                error = null
                loaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                entries = emptyList()
                cache.invalidateTypes(sessionId)
                typesRetryAt = 0L
                error = unavailableLabel
                retryMs = (retryMs * 2).coerceAtMost(30000L)
            }
            delay(retryMs)
        }
    }
    var selectedId by remember(tab, connected) { mutableStateOf<String?>(null) }
    val selected = entries.firstOrNull { it.id == selectedId }
    LaunchedEffect(selectedId, selected) {
        if (selectedId != null && selected == null) selectedId = null
    }
    val unknownDestination = stringResource(R.string.dashboard_unknown_destination)
    selected?.let { item ->
        AlertDialog(onDismissRequest = { selectedId = null }, title = { Text(item.displayTitle(unknownDestination)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.ui_destination) + item.address)
                    if (item.source.isNotBlank()) Text(stringResource(R.string.ui_source) + item.source)
                    if (item.network.isNotBlank()) Text(stringResource(R.string.ui_network) + item.network.uppercase(java.util.Locale.ROOT))
                    if (item.process.isNotBlank()) Text(stringResource(R.string.ui_process) + item.process)
                    Text(stringResource(R.string.ui_download_detail) + dashboardBytes(item.download))
                    Text(stringResource(R.string.ui_upload_detail) + dashboardBytes(item.upload))
                    Text(stringResource(R.string.ui_route) + item.detail)
                    if (item.rule.isNotBlank()) Text(stringResource(R.string.ui_rule) + item.rule)
                    if (item.start.isNotBlank()) Text(stringResource(R.string.ui_start) + item.start)
                }
            }, confirmButton = { TextButton(onClick = { selectedId = null }) { Text(stringResource(R.string.ui_close)) } })
    }
    val routeFilter = tabs.routeFilter
    var filterMenu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Card(Modifier.fillMaxSize(), shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant.copy(alpha = .35f))) {
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_active_connections) + if (loaded && error == null) " (" + entries.size + ")" else "",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Box {
                    IconButton(onClick = { filterMenu = true }) {
                        Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_filter_alt), contentDescription = stringResource(R.string.ui_filter_connections), tint = if (routeFilter == DashboardTabState.ALL_ROUTES) colors.onSurface else colors.primary)
                    }
                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                        val options = listOf(
                            DashboardTabState.ALL_ROUTES to R.string.ui_all,
                            DashboardConnectionPolicy.Route.PROXY.label to R.string.ui_proxy,
                            DashboardConnectionPolicy.Route.DIRECT.label to R.string.ui_direct,
                            DashboardConnectionPolicy.Route.OTHER.label to R.string.ui_other,
                        )
                        options.forEach { (option, labelRes) ->
                            DropdownMenuItem(
                                text = {
                                    val label = stringResource(labelRes)
                                    Text(if (routeFilter == option) "✓  $label" else label)
                                },
                                onClick = { tabs.changeRouteFilter(option); filterMenu = false },
                            )
                        }
                        DropdownMenuItem(text = { Text(stringResource(R.string.ui_search)) }, onClick = { tabs.connections.changeOpen(!searching); filterMenu = false })
                    }
                }
            }
            if (searching) OutlinedTextField(value = query, onValueChange = { tabs.connections.changeQuery(it) },
                placeholder = { Text(stringResource(R.string.ui_search_connections)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (!connected || error != null || !loaded || entries.isEmpty()) {
                Text(if (!connected) stringResource(R.string.ui_service_is_not_running) else error ?: if (!loaded) stringResource(R.string.ui_loading) else stringResource(R.string.ui_no_connections),
                    color = colors.onSurfaceVariant)
            }
            val filtered = remember(entries, routeFilter, query, unknownDestination) {
                entries.filter { item ->
                    (routeFilter == DashboardTabState.ALL_ROUTES || item.route.label == routeFilter) &&
                        item.searchText(unknownDestination).contains(query, ignoreCase = true)
                }
            }
            if (entries.isNotEmpty() && filtered.isEmpty()) Text(stringResource(R.string.ui_no_matching_connections), color = colors.onSurfaceVariant)
            if (filtered.isEmpty()) Spacer(Modifier.weight(1f))
            else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = rememberDashboardListState(tabs.connections.listState),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
              items(filtered, key = { it.id }) { item ->
                val direct = item.route == DashboardConnectionPolicy.Route.DIRECT
                val proxy = item.route == DashboardConnectionPolicy.Route.PROXY
                val tint = if (direct) androidx.compose.ui.graphics.Color(0xFF81D99A) else colors.primary
                OutlinedCard(Modifier.fillMaxWidth(), border = androidx.compose.foundation.BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = .55f)), shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceVariant.copy(alpha = .35f))) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(Modifier.size(32.dp), shape = androidx.compose.foundation.shape.CircleShape, color = colors.secondaryContainer) {
                            Box(contentAlignment = androidx.compose.ui.Alignment.Center) { DashboardBrandIcon(item.title) { Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_public), contentDescription = null, modifier = Modifier.size(22.dp), tint = colors.onSecondaryContainer) } }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(item.displayTitle(unknownDestination), style = MaterialTheme.typography.titleSmall, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(item.address, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        Column {
                            Text("↓ " + dashboardBytes(item.download), style = MaterialTheme.typography.labelSmall)
                            Text("↑ " + dashboardBytes(item.upload), style = MaterialTheme.typography.labelSmall)
                        }
                        Surface(shape = RoundedCornerShape(20.dp), color = tint.copy(alpha = .18f)) {
                            Text(if (direct) stringResource(R.string.ui_direct) else if (proxy) stringResource(R.string.ui_proxy) else item.chains.firstOrNull().orEmpty().ifBlank { stringResource(R.string.ui_other) },
                                Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = tint,
                                style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        IconButton(onClick = { selectedId = item.id }, modifier = Modifier.size(32.dp)) { Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_dash_symbol_more_vert), contentDescription = stringResource(R.string.ui_connection_details)) }
                    }
                }
              }
            }
        }
    }
}

private fun dashboardBytes(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.coerceAtLeast(0).toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) { value /= 1024; index++ }
    return if (index == 0) "${value.toLong()} B" else
        String.format(java.util.Locale.getDefault(), "%.1f %s", value, units[index])
}

