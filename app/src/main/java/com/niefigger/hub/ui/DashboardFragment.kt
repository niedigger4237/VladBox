package com.niefigger.hub.ui

import com.niefigger.hub.Key
import com.niefigger.hub.ui.compose.serviceModeTitle
import com.niefigger.hub.service.traffic.DashboardTrafficHistory
import com.niefigger.hub.service.traffic.DashboardTrafficSample
import android.os.Bundle
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.niefigger.hub.NieFiggerHub
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.niefigger.hub.R
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.ui.compose.*
import com.niefigger.hub.ui.dashboard.DashboardChainStatistics
import com.niefigger.hub.ui.dashboard.DashboardLiveProxies
import com.niefigger.hub.ui.dashboard.DashboardLiveRules
import com.niefigger.hub.ui.dashboard.DashboardLiveTab
import com.niefigger.hub.ui.dashboard.DashboardTabState
import com.niefigger.hub.ui.dashboard.rememberDashboardOverviewScroll
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

class DashboardFragment : ToolbarFragment() {
    private var dashboardVisible by mutableStateOf(false)
    private var screenInteractive by mutableStateOf(false)
    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenInteractive = NieFiggerHub.power.isInteractive
        }
    }

    override fun onStart() {
        super.onStart()
        screenInteractive = NieFiggerHub.power.isInteractive
        if (!screenReceiverRegistered) {
            ContextCompat.registerReceiver(requireContext(), screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        }
    }

    override fun onStop() {
        dashboardVisible = false
        screenInteractive = false
        if (screenReceiverRegistered) {
            requireContext().unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        screenInteractive = NieFiggerHub.power.isInteractive
        dashboardVisible = !isHidden
    }

    override fun onPause() {
        dashboardVisible = false
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        dashboardVisible = !hidden &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    }

    override fun onDestroyView() {
        dashboardVisible = false
        super.onDestroyView()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val activity = requireActivity() as MainActivity
        val model = ViewModelProvider(activity)[ConnectionViewModel::class.java]
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                HubTheme {
                    val ui by model.state.collectAsState()
                    val connected = ui.serviceState.connected
                    val dashboardActive = dashboardVisible && screenInteractive
                    val tabs = model.dashboardTabs
                    val tab = tabs.tab
                    var menuOpen by remember { mutableStateOf(false) }
                    // Ask the running service once per visible Overview/session/selection
                    // event. Never infer the active chain from the saved editor profile,
                    // and never poll while the card is hidden or the screen is off.
                    val sessionId = ui.trafficSessionId
                    val revision = ui.chainVisibilityRevision
                    val checkChain = dashboardActive && tab == 0 && connected && sessionId != 0L
                    var activeChainId by remember(checkChain, sessionId, revision) { mutableLongStateOf(0L) }
                    LaunchedEffect(checkChain, sessionId, revision) {
                        if (!checkChain) return@LaunchedEffect
                        val binder = activity.connection.service ?: return@LaunchedEffect
                        val id = try {
                            withContext(Dispatchers.IO) { binder.getActiveChainProfileId(sessionId) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            0L
                        }
                        val latest = model.state.value
                        if (activity.connection.service === binder && latest.serviceState.connected &&
                            latest.trafficSessionId == sessionId && latest.chainVisibilityRevision == revision &&
                            dashboardVisible && screenInteractive && tabs.tab == 0) {
                            activeChainId = id
                        }
                    }
                    // History is fed by the existing service speed callbacks.
                    // The clock only ages the visible chart; it never polls the core.
                    var chartNow by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
                    LaunchedEffect(connected, dashboardActive, tab) {
                        if (tab == 0 && connected && dashboardActive) {
                            while (true) {
                                chartNow = android.os.SystemClock.elapsedRealtime()
                                delay(1000)
                            }
                        }
                    }
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { activity.displayFragmentWithId(R.id.nav_configuration) }) {
                                Canvas(Modifier.size(24.dp)) {
                                    val c = androidx.compose.ui.graphics.Color.Gray
                                    drawLine(c, Offset(size.width*.2f,size.height*.5f), Offset(size.width*.85f,size.height*.5f), 2.dp.toPx())
                                    drawLine(c, Offset(size.width*.2f,size.height*.5f), Offset(size.width*.5f,size.height*.2f), 2.dp.toPx())
                                    drawLine(c, Offset(size.width*.2f,size.height*.5f), Offset(size.width*.5f,size.height*.8f), 2.dp.toPx())
                                }
                            }
                            Icon(painterResource(R.drawable.ic_dash_symbol_shield), contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.ui_dashboard), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            IconButton(onClick = { tabs.toggleSearch() }) {
                                Icon(painterResource(R.drawable.ic_dash_symbol_search), contentDescription = stringResource(R.string.ui_search_dashboard), tint = MaterialTheme.colorScheme.onSurface)
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) { Icon(painterResource(R.drawable.ic_dash_symbol_more_vert), contentDescription = stringResource(R.string.ui_dashboard_menu)) }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    listOf(stringResource(R.string.ui_overview), stringResource(R.string.ui_connections), stringResource(R.string.ui_proxies), stringResource(R.string.ui_rules)).forEachIndexed { index, label ->
                                        DropdownMenuItem(text = { Text(label) }, onClick = { tabs.tab = index; menuOpen = false })
                                    }
                                    DropdownMenuItem(text = { Text(stringResource(R.string.ui_return_to_configuration)) }, onClick = { menuOpen = false; activity.displayFragmentWithId(R.id.nav_configuration) })
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(stringResource(R.string.ui_overview), stringResource(R.string.ui_connections), stringResource(R.string.ui_proxies), stringResource(R.string.ui_rules)).forEachIndexed { index, label ->
                                Surface(modifier = Modifier.weight(1f).clickable { tabs.tab = index }, shape = RoundedCornerShape(18.dp),
                                    color = androidx.compose.animation.animateColorAsState(if (tab == index) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).value) {
                                    Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        DashboardTabIcon(index)
                                        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    }
                                }
                            }
                        }
                        // Only attach the Overview scroll state while its content exists;
                        // an empty hidden layout would otherwise clamp the saved offset.
                        val tabScroll = if (tab == 0 && dashboardActive) rememberDashboardOverviewScroll(tabs) else null
                        val contentModifier = Modifier.weight(1f).fillMaxWidth().let {
                            if (tabScroll == null) it else it.verticalScroll(tabScroll)
                        }.padding(10.dp)
                        Column(contentModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!dashboardActive) {
                                // Dispose all tab-specific effects and scopes while hidden or paused.
                            } else if (tab == 0) {
                                val green = Color(0xFF81D99A)
                                OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.outlinedCardColors(containerColor = if (connected) green.copy(alpha = .14f) else MaterialTheme.colorScheme.surfaceVariant),
                                    border = BorderStroke(1.dp, if (connected) green.copy(alpha = .6f) else MaterialTheme.colorScheme.outlineVariant)) {
                                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Icon(painterResource(if (connected) R.drawable.ic_dash_symbol_check_circle else R.drawable.ic_dashboard_idle), null, tint = if (connected) green else MaterialTheme.colorScheme.onSurfaceVariant)
                                        Column {
                                            Text(
                                                when (ui.serviceState) {
                                                    BaseService.State.Connected -> stringResource(R.string.ui_service_active)
                                                    BaseService.State.Waiting -> stringResource(R.string.sc_waiting)
                                                    BaseService.State.Connecting -> stringResource(R.string.connecting)
                                                    BaseService.State.Stopping -> stringResource(R.string.stopping)
                                                    else -> stringResource(R.string.ui_service_inactive)
                                                },
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Text(serviceModeTitle(ui.mode) + " · NF Core", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    DashboardMetric(true, ui.rx, Modifier.weight(1f))
                                    DashboardMetric(false, ui.tx, Modifier.weight(1f))
                                }
                                OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)), border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            DashboardOverviewIcon(2, MaterialTheme.colorScheme.primary)
                                            Text(stringResource(R.string.ui_traffic_last_60_s), style = MaterialTheme.typography.titleMedium)
                                        }
                                        val primary = MaterialTheme.colorScheme.primary
                                        val grid = MaterialTheme.colorScheme.outlineVariant
                                        val now = maxOf(chartNow, ui.trafficHistory.lastOrNull()?.elapsedMs ?: 0L)
                                        val samples = DashboardTrafficHistory.visible(ui.trafficHistory, now)
                                        val segments = DashboardTrafficHistory.segments(samples)
                                        val rawPeak = maxOf(125L, samples.maxOfOrNull { maxOf(it.rx, it.tx) } ?: 0L)
                                        val magnitude = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(rawPeak.toDouble())))
                                        val peak = (kotlin.math.ceil(rawPeak / magnitude) * magnitude).toLong().coerceAtLeast(rawPeak)
                                        val divisor = if (peak >= 125000) 1000000.0 else 1000.0
                                        Text(if (divisor == 1000.0) "Kbps" else "Mbps", style = MaterialTheme.typography.labelSmall)
                                        Row(Modifier.fillMaxWidth()) {
                                            Column(Modifier.width(54.dp).height(120.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                                for (i in 4 downTo 0) Text(String.format(java.util.Locale.getDefault(), "%.1f", peak * 8.0 / divisor * i / 4), style = MaterialTheme.typography.labelSmall)
                                            }
                                            Canvas(Modifier.weight(1f).height(120.dp)) {
                                            for (i in 0..4) {
                                                val y = size.height * i / 4
                                                drawLine(grid.copy(alpha = .5f), Offset(0f,y), Offset(size.width,y))
                                            }
                                            for (series in 0..1) {
                                                val tint = if (series == 0) green else primary
                                                // A missing callback is a gap, not zero traffic.
                                                fun x(sample: DashboardTrafficSample): Float =
                                                    size.width * DashboardTrafficHistory.position(sample.elapsedMs, now)
                                                fun y(sample: DashboardTrafficSample): Float =
                                                    size.height * (1f - (if (series == 0) sample.rx else sample.tx).toFloat() / peak)
                                                for (segment in segments) {
                                                    val path = Path()
                                                    segment.forEachIndexed { index, sample ->
                                                        if (index == 0) path.moveTo(x(sample), y(sample)) else {
                                                            val prev = segment[index - 1]
                                                            val mid = (x(prev) + x(sample)) / 2
                                                            path.cubicTo(mid, y(prev), mid, y(sample), x(sample), y(sample))
                                                        }
                                                    }
                                                    if (segment.size == 1) {
                                                        drawCircle(tint, radius = 2.dp.toPx(), center = Offset(x(segment.first()), y(segment.first())))
                                                    } else {
                                                        val area = Path().apply {
                                                            addPath(path)
                                                            lineTo(x(segment.last()), size.height)
                                                            lineTo(x(segment.first()), size.height)
                                                            close()
                                                        }
                                                        drawPath(area, brush = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(tint.copy(alpha = .32f), tint.copy(alpha = .03f))))
                                                        drawPath(path, tint, style = Stroke(width = 2.dp.toPx()))
                                                    }
                                                }
                                            }
                                        }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                            Text(stringResource(R.string.ui_download_legend), color = green)
                                            Spacer(Modifier.width(20.dp))
                                            Text(stringResource(R.string.ui_upload_legend), color = primary)
                                        }
                                    }
                                }
                                if (checkChain && activeChainId > 0L) {
                                    key(sessionId, activeChainId) {
                                        DashboardChainStatistics(sessionId) { activity.connection.service }
                                    }
                                }
                                DashboardMemory(dashboardActive, connected, ui.mode, tabs, ui.trafficSessionId) { activity.connection.service }
                            } else if (tab == 2) {
                                key(ui.trafficSessionId) {
                                    DashboardLiveProxies(connected, ui.trafficSessionId, model.dashboardCache, tabs) { activity.connection.service }
                                }
                            } else if (tab == 3) {
                                key(ui.trafficSessionId) {
                                    DashboardLiveRules(connected, ui.trafficSessionId, model.dashboardCache, tabs.rules) { activity.connection.service }
                                }
                            } else {
                                key(ui.trafficSessionId) {
                                    DashboardLiveTab(tab, connected, ui.trafficSessionId, model.dashboardCache, tabs) { activity.connection.service }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardMetric(download: Boolean, value: String, modifier: Modifier) {
    OutlinedCard(modifier, shape = RoundedCornerShape(12.dp), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)), border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(if (download) R.drawable.ic_dash_symbol_download else R.drawable.ic_dash_symbol_upload), contentDescription = null, modifier = Modifier.size(22.dp), tint = if (download) Color(0xFF81D99A) else MaterialTheme.colorScheme.primary)
                Text(if (download) stringResource(R.string.ui_download) else stringResource(R.string.ui_upload), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            }
            Text(value.trimStart('▲', '▼', ' ').ifBlank { "—" }, style = MaterialTheme.typography.titleLarge, color = if (download) Color(0xFF81D99A) else MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun DashboardTabIcon(index: Int) {
    val icon = when (index) {
        0 -> R.drawable.ic_dash_symbol_home
        1 -> R.drawable.ic_dash_symbol_swap_horiz
        2 -> R.drawable.ic_dash_symbol_layers
        else -> R.drawable.ic_dash_symbol_format_list_bulleted
    }
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
}

@Composable
private fun DashboardMemory(visible: Boolean, connected: Boolean, mode: String, tabs: DashboardTabState, sessionId: Long,
    service: () -> com.niefigger.hub.aidl.IHubService?) {
    val rootMode = mode in setOf(Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)
    var sample by remember(connected, mode, sessionId) { mutableStateOf<DashboardMemorySample?>(null) }
    val rootSampler = remember(mode, sessionId) { com.niefigger.hub.bg.root.RootMemorySampler() }
    val expanded = tabs.memoryExpanded
    LaunchedEffect(visible, connected, mode, sessionId, expanded) {
        while (visible) {
            val binder = service()
            val measured = kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                val session = runCatching { binder?.selectorSessionId }.getOrNull()
                val info = android.os.Debug.MemoryInfo()
                android.os.Debug.getMemoryInfo(info)
                val runtime = Runtime.getRuntime()
                val servicePss = runCatching { binder?.servicePssBytes?.takeIf { it > 0L } }.getOrNull()
                val corePss = if (connected && rootMode && sessionId != 0L && session == sessionId)
                    rootSampler.read() else null
                val confirmed = runCatching { binder?.selectorSessionId }.getOrNull()
                DashboardMemorySample(info.totalPss.toLong() * 1024,
                    runtime.totalMemory() - runtime.freeMemory(), runtime.maxMemory(),
                    android.os.Debug.getNativeHeapAllocatedSize(), servicePss,
                    corePss.takeIf { session == confirmed && session == sessionId })
            }
            sample = if (service() === binder) measured else null
            delay(if (expanded) 10000L else 30000L)
        }
    }
    val colors = MaterialTheme.colorScheme
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceVariant.copy(alpha = .45f)),
        border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = .55f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Canvas(Modifier.size(24.dp)) {
                    val tint = colors.primary
                    val stroke = 1.5.dp.toPx()
                    drawRect(tint, topLeft = Offset(size.width * .22f, size.height * .22f),
                        size = androidx.compose.ui.geometry.Size(size.width * .56f, size.height * .56f), style = Stroke(stroke))
                    for (i in 1..3) {
                        val p = size.width * (.22f + i * .14f)
                        drawLine(tint, Offset(p, 0f), Offset(p, size.height * .22f), stroke)
                        drawLine(tint, Offset(p, size.height * .78f), Offset(p, size.height), stroke)
                        drawLine(tint, Offset(0f, p), Offset(size.width * .22f, p), stroke)
                        drawLine(tint, Offset(size.width * .78f, p), Offset(size.width, p), stroke)
                    }
                }
                Text(stringResource(R.string.ui_memory_usage), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { tabs.memoryExpanded = !expanded }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text(if (expanded) stringResource(R.string.ui_less) else stringResource(R.string.ui_details)) }
            }
            val current = sample
            fun mb(value: Long?): String = value?.let { String.format(java.util.Locale.getDefault(), "%.1f MiB", it / 1048576.0) } ?: "—"
            val rows = listOf(stringResource(R.string.ui_app_process_pss) to mb(current?.pss),
                stringResource(R.string.ui_java_heap) to (mb(current?.javaUsed) + " / " + mb(current?.javaLimit)),
                stringResource(R.string.ui_native_heap_allocated) to mb(current?.nativeAllocated),
                stringResource(R.string.ui_background_service_pss) to mb(current?.backgroundPss),
                stringResource(R.string.ui_root_core_pss) to if (rootMode && connected) mb(current?.rootPss) else "—")
            val pssValues = listOfNotNull(current?.pss, current?.backgroundPss, current?.rootPss)
            val complete = current != null && current.backgroundPss != null && (!connected || !rootMode || current.rootPss != null)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (complete) stringResource(R.string.ui_ui_service_core_pss) else stringResource(R.string.ui_measured_process_pss), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text(mb(pssValues.takeIf { it.isNotEmpty() }?.sum()), style = MaterialTheme.typography.titleMedium)
            }
            if (expanded) rows.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, Modifier.weight(1f), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text(value, style = MaterialTheme.typography.labelMedium)
                }
            }
            if (current != null) {
                val ratio = (current.javaUsed.toFloat() / current.javaLimit.coerceAtLeast(1)).coerceIn(0f, 1f)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.ui_java_heap) + " · " + mb(current.javaUsed) + " / " + mb(current.javaLimit), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text(String.format(java.util.Locale.getDefault(), "%.1f%%", ratio * 100), style = MaterialTheme.typography.labelLarge)
                }
                LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
            }
            if (expanded) Text(stringResource(R.string.ui_measured_ui_service_and_root_core_only_helper_processes_are_not_included_heap_values_overlap_pss_means_unavailable_or_inactive),
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

private data class DashboardMemorySample(val pss: Long, val javaUsed: Long, val javaLimit: Long, val nativeAllocated: Long, val backgroundPss: Long?, val rootPss: Long?)

@Composable
private fun DashboardOverviewIcon(kind: Int, tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val s = size.width / 24f
        fun line(x: Float, y: Float, a: Float, b: Float) =
            drawLine(tint, Offset(x*s,y*s), Offset(a*s,b*s), 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        if (kind == 2) {
            line(3f,20f,3f,4f); line(3f,20f,21f,20f)
            line(6f,15f,10f,10f); line(10f,10f,14f,13f); line(14f,13f,21f,5f)
        } else {
            val tip = if (kind == 0) 17f else 4f
            val tail = if (kind == 0) 4f else 17f
            val wing = if (kind == 0) 11f else 10f
            line(12f,tail,12f,tip); line(6f,wing,12f,tip); line(18f,wing,12f,tip)
            line(5f,21f,19f,21f)
        }
    }
}
