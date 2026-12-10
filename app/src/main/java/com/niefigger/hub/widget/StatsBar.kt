package com.niefigger.hub.widget

import com.niefigger.hub.util.android.serviceErrorMessage
import com.niefigger.hub.ui.compose.serviceModeTitle
import com.niefigger.hub.bg.ProcessRuntimeState
import android.annotation.SuppressLint
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.ViewModelProvider
import com.niefigger.hub.ui.compose.ConnectionViewModel
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.res.painterResource
import com.niefigger.hub.ui.compose.ConnectionPower
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.ComposeView
import com.niefigger.hub.ui.compose.HubTheme
import android.content.Context
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.widget.TooltipCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.isActive
import androidx.lifecycle.withStarted
import com.google.android.material.card.MaterialCardView
import com.niefigger.hub.R
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.proto.isRawCoreConfig
import com.niefigger.hub.bg.proto.ConnectionCountry
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.stringResource
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class StatsBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialCardViewStyle,
) : MaterialCardView(context, attrs, defStyleAttr) {
    private val model by lazy { ViewModelProvider(context as MainActivity)[ConnectionViewModel::class.java] }
    private var composeInitialized = false
    private val countryCode = mutableStateOf<String?>(null)
    private val countryLoading = mutableStateOf(false)
    private var countryJob: kotlinx.coroutines.Job? = null
    private var countryProfile: Long? = null
    private var countryMode: String? = null
    private var countryGeneration = 0L
    private var latencyGeneration = 0L

    // Retry quickly while AWG may be negotiating, then back off to save battery.
    private fun retryDelay(failures: Int): Long = when (failures) {
        1, 2 -> 3000L
        3 -> 10000L
        else -> 30000L
    }

    private fun isCurrent(profile: Long, mode: String): Boolean =
        ProcessRuntimeState.serviceState.connected && DataStore.currentProfile == profile && DataStore.serviceMode == mode
    private val latencyMs = mutableStateOf<Int?>(null)
    private val latencyLoading = mutableStateOf(false)
    private val latencyFailed = mutableStateOf(false)

    fun refreshConnectionCountry(force: Boolean = false) {
        val activity = context as MainActivity
        if (!ProcessRuntimeState.serviceState.connected) {
            countryGeneration++
            latencyGeneration++
            countryJob?.cancel()
            countryJob = null
            countryProfile = null
            countryMode = null
            countryCode.value = null
            countryLoading.value = false
            connectionTestJob?.cancel()
            connectionTestJob = null
            latencyMs.value = null
            latencyLoading.value = false
            latencyFailed.value = false
            return
        }
        val profile = DataStore.currentProfile
        val mode = DataStore.serviceMode
        val changed = countryProfile != profile || countryMode != mode
        if (!force && !changed) return
        if (changed) {
            latencyGeneration++
            connectionTestJob?.cancel()
            connectionTestJob = null
            latencyMs.value = null
            latencyLoading.value = false
            latencyFailed.value = false
        }
        if (changed || force) startLatencyTest(manual = false, refresh = true)
        if (!changed && countryLoading.value) return
        val generation = ++countryGeneration
        countryJob?.cancel()
        countryProfile = profile
        countryMode = mode
        countryCode.value = null
        countryLoading.value = true
        countryJob = activity.lifecycleScope.launch {
            fun current() = generation == countryGeneration && isCurrent(profile, mode)
            activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var failures = 0
                try {
                    delay(350L)
                    while (isActive && current() && countryCode.value == null) {
                        countryLoading.value = true
                        val code = try {
                            ConnectionCountry.lookup()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        if (!current()) break
                        countryCode.value = code
                        countryLoading.value = false
                        if (code != null) break
                        failures = (failures + 1).coerceAtMost(4)
                        delay(retryDelay(failures))
                    }
                } finally {
                    if (current()) countryLoading.value = false
                }
            }
        }
    }
    var allowShow = true
    var onPowerClick: () -> Unit = {}
    private val powerVisible = androidx.compose.runtime.mutableStateOf(true)
    fun setPowerVisible(visible: Boolean) { powerVisible.value = visible }

    fun performShow() {
        powerVisible.value = true
        if (allowShow) visibility = View.VISIBLE
        refreshMode()
    }

    fun performHide() {
        visibility = View.GONE
    }

    private fun refreshMode() {
        model.updateMode(DataStore.serviceMode)
    }

    override fun setOnClickListener(l: OnClickListener?) {
        super.setOnClickListener(l)
        if (!composeInitialized) {
            composeInitialized = true
            setCardBackgroundColor(android.graphics.Color.TRANSPARENT)
            findViewById<ComposeView>(R.id.stats_compose).apply {
                setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    val ui = model.state.collectAsState().value
                    HubTheme {
                        val colors = MaterialTheme.colorScheme
                        val accent = if (ui.connected) colors.tertiary else colors.primary
                        Surface(
                            shape = RoundedCornerShape(26.dp),
                            color = colors.surfaceContainerHigh,
                            border = BorderStroke(1.dp, accent.copy(alpha = .38f))
                        ) {
                            Box {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (ui.connected) CountryStrip()
                                    Column(Modifier.fillMaxWidth().clickable { performClick() },
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                            if (ui.connected) Icon(painterResource(R.drawable.ic_dash_symbol_check_circle), contentDescription = null, modifier = Modifier.size(18.dp), tint = accent)
                                            Text(if (ui.connected) stringResource(R.string.connection_panel_connected) else ui.status,
                                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        }
                                        Text(serviceModeTitle(ui.mode), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SpeedIndicator("Download", ui.rx, false, Modifier.weight(1f).clickable { performClick() })
                                        Box(Modifier.size(80.dp)) { if (powerVisible.value) ConnectionPower(ui.serviceState, onPowerClick, tonalRing = true) }
                                        SpeedIndicator("Upload", ui.tx, true, Modifier.weight(1f).clickable { performClick() })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun CountryStrip() {
        val colors = MaterialTheme.colorScheme
        val code = countryCode.value
        val accent = colors.tertiary
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.surfaceContainerHighest,
            border = BorderStroke(1.dp, colors.outlineVariant)
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f).heightIn(min = 42.dp).clickable { refreshConnectionCountry(force = true) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(shape = RoundedCornerShape(12.dp), color = colors.secondaryContainer, modifier = Modifier.size(38.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            if (code != null) Text(ConnectionCountry.flag(code), fontSize = 24.sp)
                            else if (countryLoading.value) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(painterResource(R.drawable.ic_dash_symbol_public), contentDescription = null, tint = colors.onSecondaryContainer)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(if (code != null) ConnectionCountry.name(code) else stringResource(if (countryLoading.value) R.string.connection_country_loading else R.string.connection_country_unknown),
                            style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(R.string.connection_panel_location), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                    Icon(painterResource(R.drawable.ic_dash_symbol_refresh), contentDescription = stringResource(R.string.connection_panel_refresh_country), modifier = Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                }
                Box(Modifier.width(1.dp).height(30.dp).background(colors.outlineVariant))
                val tint = when {
                    latencyFailed.value -> colors.error
                    latencyMs.value != null -> accent
                    else -> colors.onSurfaceVariant
                }
                Surface(onClick = { testConnection() }, enabled = !latencyLoading.value,
                    shape = RoundedCornerShape(16.dp), color = tint.copy(alpha = .12f), contentColor = tint) {
                    Row(Modifier.widthIn(min = 68.dp, max = 112.dp).heightIn(min = 42.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                        if (latencyLoading.value) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = tint)
                        else Icon(painterResource(R.drawable.ic_dash_symbol_bolt), contentDescription = stringResource(R.string.connection_test), modifier = Modifier.size(16.dp), tint = tint)
                        Text(if (latencyFailed.value) stringResource(R.string.unavailable) else latencyMs.value?.let { "$it ms" } ?: "—",
                            style = if (latencyFailed.value) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun SpeedIndicator(label: String, speed: String, upload: Boolean, modifier: Modifier) {
        val colors = MaterialTheme.colorScheme
        val tint = if (upload) colors.primary else colors.tertiary
        Surface(modifier = modifier, shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerHighest.copy(alpha = .72f)) {
            Column(Modifier.padding(horizontal = 4.dp, vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(painterResource(if (upload) R.drawable.ic_dash_symbol_upload else R.drawable.ic_dash_symbol_download),
                    contentDescription = null, modifier = Modifier.size(22.dp), tint = tint)
                Text(speed.trimStart('▲', '▼', ' ').ifBlank { "0 B/s" }, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }

    private fun setStatus(text: CharSequence) {
        model.updateStatus(text.toString())
        TooltipCompat.setTooltipText(this, text)
    }

    private var stateUiJob: kotlinx.coroutines.Job? = null

    fun changeState(state: BaseService.State) {
        val activity = context as MainActivity
        stateUiJob?.cancel()
        fun postWhenStarted(what: () -> Unit) {
            stateUiJob = activity.lifecycleScope.launch(Dispatchers.Main) {
                delay(100L)
                activity.lifecycle.withStarted { what() }
            }
        }
        refreshMode()
        val connected = state == BaseService.State.Connected
        model.updateConnected(connected)
        refreshConnectionCountry()
        if (state == BaseService.State.Connected) {
            postWhenStarted {
                if (allowShow) performShow()
                setStatus(app.getText(R.string.vpn_connected))
            }
        } else {
            postWhenStarted {
                if (allowShow) performShow() else performHide()
            }
            updateSpeed(0, 0)
            setStatus(
                context.getText(
                    when (state) {
                        BaseService.State.Connecting -> R.string.connecting
                        BaseService.State.Stopping -> R.string.stopping
                        BaseService.State.Waiting -> R.string.sc_waiting
                        else -> R.string.not_connected
                    }
                )
            )
        }
    }

    @SuppressLint("SetTextI18n")
    fun updateSpeed(txRate: Long, rxRate: Long, sessionId: Long = 0L, sampledAtMs: Long = 0L,
                    rateValid: Boolean = true) {
        val tx = "▲  ${
            context.getString(
                R.string.speed, Formatter.formatFileSize(context, txRate)
            )
        }"
        val rx = "▼  ${
            context.getString(
                R.string.speed, Formatter.formatFileSize(context, rxRate)
            )
        }"
        model.updateSpeed(tx, rx, txRate, rxRate, sessionId, sampledAtMs, rateValid)
    }

    private var connectionTestJob: kotlinx.coroutines.Job? = null

    fun testConnection() = startLatencyTest(manual = true, refresh = true)

    private fun startLatencyTest(manual: Boolean, refresh: Boolean = false) {
        val activity = context as MainActivity
        if (!ProcessRuntimeState.serviceState.connected || latencyLoading.value) return
        if (!refresh && connectionTestJob?.isActive == true) return
        val profile = DataStore.currentProfile
        val mode = DataStore.serviceMode
        val rootMode = mode in listOf(
            com.niefigger.hub.Key.MODE_ROOT_TUN, com.niefigger.hub.Key.MODE_ROOT_TPROXY,
            com.niefigger.hub.Key.MODE_ROOT_TUN2SOCKS, com.niefigger.hub.Key.MODE_ROOT_BPF2SOCKS)
        val generation = ++latencyGeneration
        connectionTestJob?.cancel()
        if (refresh) latencyMs.value = null
        latencyFailed.value = false
        latencyLoading.value = true
        connectionTestJob = activity.lifecycleScope.launch {
            fun current() = generation == latencyGeneration && isCurrent(profile, mode)
            var notifyManualFailure = manual
            activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var failures = 0
                try {
                    while (isActive && current() && latencyMs.value == null) {
                        latencyLoading.value = true
                        val url = DataStore.connectionTestURL
                        try {
                            val elapsed = kotlinx.coroutines.withTimeout(com.niefigger.hub.bg.proto.LATENCY_REQUEST_TIMEOUT_MS) {
                                val raw = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    com.niefigger.hub.database.HubDatabase.proxyDao.getById(profile)?.isRawCoreConfig() == true
                                }
                                if (raw) kotlinx.coroutines.withContext(Dispatchers.IO) { activity.urlTest() }
                                else {
                                    if (rootMode && !manual && failures == 0)
                                        com.niefigger.hub.bg.proto.awaitRootLatencyApi(::current)
                                    com.niefigger.hub.bg.proto.activeProfileDelay(profile, url, sameSession = { current() })
                                }
                            }
                            check(elapsed > 0) { "No valid latency returned" }
                            if (!current()) break
                            latencyMs.value = elapsed
                            latencyFailed.value = false
                            if (manual) TooltipCompat.setTooltipText(this@StatsBar, activity.getString(
                                if (url.startsWith("https://", true)) R.string.connection_test_available
                                else R.string.connection_test_available_http, elapsed))
                        } catch (e: Exception) {
                            if (e is CancellationException && e !is TimeoutCancellationException) throw e
                            if (!isActive || !current()) break
                            latencyMs.value = null
                            latencyFailed.value = true
                            if (failures == 0) {
                                // Record error classes and HTTP status only, never URLs, tokens or response bodies.
                                val causes = generateSequence<Throwable>(e) { it.cause }.take(6).joinToString(" -> ") { cause ->
                                    if (cause is com.niefigger.hub.bg.proto.ClashHttpException)
                                        "${cause.javaClass.simpleName}(HTTP ${cause.status})"
                                    else if (cause is com.niefigger.hub.bg.proto.RootApiProcessException)
                                        "${cause.javaClass.simpleName}(exit ${cause.exitCode})"
                                    else cause.javaClass.simpleName
                                }
                                Logs.w("Latency test failed: $causes")
                            }
                            if (notifyManualFailure) {
                                activity.snackbar(activity.getString(R.string.connection_test_error, activity.serviceErrorMessage(e.readableMessage))).show()
                                notifyManualFailure = false
                            }
                        } finally {
                            if (current()) latencyLoading.value = false
                        }
                        if (latencyMs.value != null) break
                        failures = (failures + 1).coerceAtMost(4)
                        delay(retryDelay(failures))
                    }
                } finally {
                    if (current()) latencyLoading.value = false
                }
            }
        }
    }
}
