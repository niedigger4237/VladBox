package com.niefigger.hub.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceDataStore
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Lock
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.niefigger.hub.R
import com.niefigger.hub.Key
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.root.ServiceControl
import com.niefigger.hub.bg.root.ServiceCronParseResult
import com.niefigger.hub.bg.root.parseServiceCron
import com.niefigger.hub.bg.root.validServiceControlSsids
import com.niefigger.hub.bg.root.validServiceControlBssids
import com.niefigger.hub.bg.root.RootHealth
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.ui.compose.HubTheme
import com.niefigger.hub.ui.servicecontrol.ServiceControlPublication
import com.niefigger.hub.ui.servicecontrol.ServiceControlFieldEdit
import com.niefigger.hub.ui.servicecontrol.ServiceControlSnapshot

class ServiceControlActivity : ThemedActivity(), OnPreferenceDataStoreChangeListener {
    private val publication = ServiceControlPublication()
    private var connection: HubConnection? = null
    private var snapshotJob: Job? = null
    private var active = false
    private var preferencesRevision by mutableLongStateOf(0L)
    private var rootMode by mutableStateOf(false)
    private var snapshot by mutableStateOf(ServiceControlSnapshot.EMPTY)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ComposeView(this).apply {
            setContent {
                HubTheme {
                    ServiceControlScreen(rootMode, snapshot, preferencesRevision, ::updateBoolean, ::saveField) { finish() }
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        active = true
        DataStore.configurationStore.registerChangeListener(this)
        preferencesRevision++
        refreshMode()
    }

    override fun onResume() {
        super.onResume()
        preferencesRevision++
        refreshMode()
    }

    override fun onStop() {
        active = false
        DataStore.configurationStore.unregisterChangeListener(this)
        detach()
        super.onStop()
    }

    private fun clearSnapshot() {
        snapshotJob?.cancel()
        snapshotJob = null
        snapshot = ServiceControlSnapshot.EMPTY
    }

    private fun detach() {
        publication.detach()
        val previous = connection
        connection = null
        clearSnapshot()
        previous?.disconnect(this)
    }

    private fun refreshMode() {
        if (!active) return
        rootMode = isRootServiceControlMode(DataStore.serviceMode)
        if (!rootMode) {
            detach()
        } else if (connection == null) {
            val owner = publication.attach() ?: return
            val current = HubConnection(HubConnection.CONNECTION_ID_SERVICE_CONTROL)
            connection = current
            current.connect(this, object : HubConnection.Callback {
                override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) = Unit

                override fun cbServiceControlChanged(snapshot: LongArray) {
                    if (canPublish(current) && publication.acceptsLive(owner))
                        ServiceControlSnapshot.decode(snapshot)?.let { this@ServiceControlActivity.snapshot = it }
                }

                override fun onServiceConnected(service: IHubService) {
                    if (!canPublish(current)) return
                    val ticket = publication.connected(owner) ?: return
                    clearSnapshot()
                    snapshotJob = lifecycleScope.launch {
                        // HubConnection retains service identity and event watermark checks.
                        val raw = withContext(Dispatchers.IO) {
                            try { service.serviceControlSnapshot } catch (_: android.os.RemoteException) { null }
                        } ?: return@launch
                        val decoded = ServiceControlSnapshot.decode(raw) ?: return@launch
                        if (canPublish(current) && publication.acceptsSnapshot(owner, ticket) &&
                            current.noteServiceControlSnapshot(service, decoded.eventAt)) snapshot = decoded
                    }
                }

                override fun onServiceDisconnected() {
                    if (connection === current && publication.disconnected(owner)) clearSnapshot()
                    // Android reconnects an existing binding when the service returns.
                }
            })
        }
    }

    private fun canPublish(source: HubConnection): Boolean =
        active && connection === source && !isFinishing && !isDestroyed &&
            isRootServiceControlMode(DataStore.serviceMode)

    private fun canEditPreferences(): Boolean = active && !isFinishing && !isDestroyed

    private fun updateBoolean(key: String, value: Boolean, opposite: String?) {
        if (!canEditPreferences()) return
        val store = DataStore.configurationStore
        if (value && opposite != null) store.putBoolean(opposite, false)
        store.putBoolean(key, value)
    }

    private fun saveField(key: String, baseline: String, draft: String) {
        val store = DataStore.configurationStore
        ServiceControlFieldEdit.commit(baseline, draft, ::canEditPreferences,
            { store.getString(key).orEmpty() }, { store.putString(key, it) })
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key == Key.SERVICE_MODE) runOnUiThread { refreshMode() }
        else if (key.startsWith("sc")) runOnUiThread {
            if (active) preferencesRevision++
        }
    }
}

private fun isRootServiceControlMode(mode: String) = mode in listOf(
    Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceControlScreen(
    rootMode: Boolean, snapshot: ServiceControlSnapshot, revision: Long,
    updateBoolean: (String, Boolean, String?) -> Unit,
    saveField: (String, String, String) -> Unit, close: () -> Unit,
) {
    val store = DataStore.configurationStore
    val serviceState = snapshot.state
    fun enabled(key: String): Boolean = store.getBoolean(key, false)
    val master = enabled("scEnabled")
    val effectivePolicy by produceState<com.google.gson.JsonObject?>(null, revision) {
        value = withContext(Dispatchers.IO) { ServiceControl.toJson() }
    }
    var page by rememberSaveable { mutableStateOf("home") }
    BackHandler(enabled = page != "home") { page = "home" }
    val pageTitle = when (page) {
        "schedule" -> stringResource(R.string.sc_schedule)
        "wifi" -> "Wi-Fi"
        "keyguard" -> stringResource(R.string.sc_keyguard)
        else -> stringResource(R.string.service_control)
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(pageTitle) },
            navigationIcon = { IconButton(onClick = { if (page == "home") close() else page = "home" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.sc_ui_back)) } })
    }) { padding ->
        key(page) {
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (page == "home" && rootMode && (serviceState.started || serviceState == BaseService.State.Stopping)) ControlCard {
                Text(stringResource(R.string.sc_ui_supervisor_status), style = MaterialTheme.typography.titleLarge)
                val statusText = when (serviceState) {
                    BaseService.State.Connecting -> R.string.sc_ui_traffic_starting
                    BaseService.State.Stopping -> R.string.sc_ui_traffic_stopping
                    else -> when (snapshot.health) {
                        RootHealth.RUNNING -> R.string.sc_ui_traffic_active
                        RootHealth.INACTIVE -> if (serviceState == BaseService.State.Waiting) R.string.sc_ui_traffic_paused else R.string.sc_ui_traffic_stopped
                        RootHealth.ABSENT -> R.string.sc_ui_traffic_stopped
                        RootHealth.FAILED -> R.string.sc_ui_supervisor_failed
                        RootHealth.CYCLE_FAILED -> R.string.nf_sc_cycle_failed
                        RootHealth.TRANSITIONING -> R.string.sc_ui_traffic_transitioning
                        RootHealth.UNKNOWN -> R.string.sc_ui_supervisor_unavailable
                    }
                }
                Text(stringResource(statusText), style = MaterialTheme.typography.bodyMedium)
            }
            if (page == "home" && rootMode && serviceState.started) ControlCard {
                Text(stringResource(R.string.need_reload), style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(
                    enabled = serviceState in listOf(BaseService.State.Connected, BaseService.State.Waiting),
                    onClick = {
                        if (serviceState in listOf(BaseService.State.Connected, BaseService.State.Waiting) &&
                            isRootServiceControlMode(DataStore.serviceMode)) {
                            NieFiggerHub.reloadService()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.apply)) }
            }
            if (page == "home") {
            if (!rootMode) ControlCard { Text(stringResource(R.string.sc_ui_root_only), style = MaterialTheme.typography.bodyMedium) }
            ControlCard {
                ControlSwitch(stringResource(R.string.sc_enable), master, true, stringResource(R.string.sc_enable_sum)) {
                    updateBoolean("scEnabled", it, null)
                }
                val hasStart = effectivePolicy?.let(ServiceControl::hasStartRule) == true
                ControlSwitch(stringResource(R.string.sc_monitor_only), enabled("scMonitorOnly"), master && (hasStart || enabled("scMonitorOnly")), stringResource(R.string.sc_monitor_only_sum)) {
                    updateBoolean("scMonitorOnly", it, null)
                }
            }
            Text(stringResource(R.string.sc_ui_automation), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            ControlDestination(Icons.Default.Schedule, stringResource(R.string.sc_schedule), stringResource(R.string.sc_ui_schedule_desc), effectivePolicy?.getAsJsonObject("schedule")?.get("enabled")?.asBoolean == true) { page = "schedule" }
            ControlDestination(Icons.Default.Wifi, "Wi-Fi", stringResource(R.string.sc_ui_wifi_desc), effectivePolicy?.getAsJsonObject("wifi")?.get("enabled")?.asBoolean == true) { page = "wifi" }
            if (Build.VERSION.SDK_INT >= 33) ControlDestination(Icons.Default.Lock, stringResource(R.string.sc_keyguard), stringResource(R.string.sc_ui_keyguard_desc), effectivePolicy?.getAsJsonObject("keyguard")?.get("enabled")?.asBoolean == true) { page = "keyguard" }
            }
            if (page == "schedule") ControlCard {
                Text(stringResource(R.string.sc_schedule), style = MaterialTheme.typography.titleLarge)
                ControlSwitch(stringResource(R.string.sc_schedule_enable), enabled("scSchedule"), master) {
                    updateBoolean("scSchedule", it, null)
                }
                val active = master && enabled("scSchedule")
                DailyScheduleField("scStartCron", stringResource(R.string.sc_start_cron), active, store.getString("scStartCron").orEmpty()) { baseline, draft ->
                    saveField("scStartCron", baseline, draft)
                }
                HorizontalDivider()
                DailyScheduleField("scStopCron", stringResource(R.string.sc_stop_cron), active, store.getString("scStopCron").orEmpty()) { baseline, draft ->
                    saveField("scStopCron", baseline, draft)
                }
                Text(stringResource(R.string.sc_cron_sum), style = MaterialTheme.typography.bodySmall)
            }
            if (page == "wifi") ControlCard {
                Text("Wi-Fi", style = MaterialTheme.typography.titleLarge)
                ControlSwitch(stringResource(R.string.sc_wifi_enable), enabled("scWifi"), master, stringResource(R.string.sc_wifi_sum)) {
                    updateBoolean("scWifi", it, null)
                }
                val active = master && enabled("scWifi")
                val rules = listOf(
                    Triple("connectStart", "connectStop", R.string.sc_wifi_connect_start),
                    Triple("connectStop", "connectStart", R.string.sc_wifi_connect_stop),
                    Triple("disconnectStart", "disconnectStop", R.string.sc_wifi_disconnect_start),
                    Triple("disconnectStop", "disconnectStart", R.string.sc_wifi_disconnect_stop)
                )
                rules.forEach { (name, opposite, title) ->
                    HorizontalDivider()
                    val key = "scWifi_$name"
                    ControlSwitch(stringResource(title), enabled(key), active) {
                        updateBoolean(key, it, "scWifi_$opposite")
                    }
                    if (enabled(key)) {
                        ControlSwitch(stringResource(R.string.sc_any_wifi), enabled("${key}_any"), active, stringResource(R.string.sc_any_wifi_sum)) {
                            updateBoolean("${key}_any", it, null)
                        }
                        if (!enabled("${key}_any")) {
                        ControlField("${key}_ssids", "SSID", active, false, store.getString("${key}_ssids").orEmpty()) { baseline, draft ->
                            saveField("${key}_ssids", baseline, draft)
                        }
                        ControlField("${key}_bssids", "BSSID", active, false, store.getString("${key}_bssids").orEmpty()) { baseline, draft ->
                            saveField("${key}_bssids", baseline, draft)
                        }
                        Text(stringResource(R.string.sc_ids_hint), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if (page == "keyguard" && Build.VERSION.SDK_INT >= 33) ControlCard {
                Text(stringResource(R.string.sc_keyguard), style = MaterialTheme.typography.titleLarge)
                ControlSwitch(stringResource(R.string.sc_keyguard_enable), enabled("scKeyguard"), master, stringResource(R.string.sc_keyguard_sum)) {
                    updateBoolean("scKeyguard", it, null)
                }
                val active = master && enabled("scKeyguard")
                listOf(
                    Triple("scLockStart", "scLockStop", R.string.sc_lock_start),
                    Triple("scLockStop", "scLockStart", R.string.sc_lock_stop),
                    Triple("scUnlockStart", "scUnlockStop", R.string.sc_unlock_start),
                    Triple("scUnlockStop", "scUnlockStart", R.string.sc_unlock_stop)
                ).forEach { (key, opposite, title) ->
                    ControlSwitch(stringResource(title), enabled(key), active) {
                        updateBoolean(key, it, opposite)
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun ControlCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun ControlSwitch(title: String, checked: Boolean, enabled: Boolean, summary: String = "", change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = change, enabled = enabled)
    }
}

@Composable
private fun ControlField(
    key: String, title: String, enabled: Boolean, cron: Boolean, value: String,
    save: (String, String) -> Unit,
) {
    var draft by remember(key, value, enabled) { mutableStateOf(value) }
    var editing by remember(key, value, enabled) { mutableStateOf(false) }
    OutlinedButton(onClick = { draft = value; editing = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(if (value.isBlank()) title else "$title: $value")
    }
    if (editing && enabled) {
        val valid = when {
            cron -> draft.isBlank() || parseServiceCron(draft) is ServiceCronParseResult.Valid
            key.endsWith("_ssids") -> validServiceControlSsids(draft)
            key.endsWith("_bssids") -> validServiceControlBssids(draft)
            else -> true
        }
        val error = when {
            cron -> R.string.sc_invalid_cron
            key.endsWith("_ssids") -> R.string.sc_invalid_ssid
            else -> R.string.sc_invalid_bssid
        }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(title) },
            text = { OutlinedTextField(value = draft, onValueChange = { draft = it }, isError = !valid,
                singleLine = cron, supportingText = { if (!valid) Text(stringResource(error)) }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(enabled = valid, onClick = {
                save(value, draft)
                editing = false
            }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(android.R.string.cancel)) } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ControlDestination(icon: ImageVector, title: String, description: String, active: Boolean, open: () -> Unit) {
    Card(onClick = open, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(description, style = MaterialTheme.typography.bodyMedium)
                Text(if (active) stringResource(R.string.sc_ui_enabled) else stringResource(R.string.sc_ui_disabled), style = MaterialTheme.typography.labelMedium,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DailyScheduleField(
    key: String, title: String, enabled: Boolean, value: String,
    save: (String, String) -> Unit,
) {
    val fields = value.trim().split(Regex("\\s+"))
    val minute = fields.getOrNull(0)?.toIntOrNull()
    val hour = fields.getOrNull(1)?.toIntOrNull()
    val daily = fields.size == 5 && fields.drop(2).all { it == "*" } &&
        minute != null && minute in 0..59 && hour != null && hour in 0..23
    var picking by rememberSaveable(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(value, enabled) {
        if (!enabled || picking != value) picking = null
    }
    val time = if (daily) java.lang.String.format(java.util.Locale.ROOT, "%02d:%02d", hour, minute) else null
    Text(title, style = MaterialTheme.typography.titleMedium)
    FilledTonalButton(onClick = { picking = value }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(time?.let { stringResource(R.string.sc_ui_daily_time, it) } ?: if (value.isBlank()) stringResource(R.string.sc_ui_choose_time) else stringResource(R.string.sc_ui_replace_schedule))
    }
    ControlField(key, stringResource(R.string.sc_ui_advanced_cron), enabled, true, value, save)
    val baseline = picking
    if (enabled && baseline != null && baseline == value) {
        val state = rememberTimePickerState(initialHour = if (daily) hour!! else 8,
            initialMinute = if (daily) minute!! else 0, is24Hour = true)
        AlertDialog(onDismissRequest = { picking = null },
            title = { Text(title) },
            text = { TimeInput(state = state) },
            confirmButton = { TextButton(onClick = {
                save(baseline, "${state.minute} ${state.hour} * * *")
                picking = null
            }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(onClick = { picking = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}
