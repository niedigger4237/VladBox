package com.niefigger.hub.ui.profile

import android.os.Bundle
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.niefigger.hub.R
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.ui.ThemedActivity
import com.niefigger.hub.ui.compose.HubTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import com.niefigger.hub.Key
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.database.DataStore

/** Separate from the mutable profile-editor cache; safe to open during a connection. */
class AutoSelectDetailsActivity : ThemedActivity() {
    private val transfer get() = com.niefigger.hub.database.SelectionTransfer.values()
        .firstOrNull { it.name == intent.getStringExtra("selectionTransfer") }
    private val editing get() = intent.getBooleanExtra("selectionEditor", false) || transfer != null
    private var sourceId by mutableStateOf<Long?>(null)
    private var personal by mutableStateOf(false)
    private var issue by mutableStateOf<com.niefigger.hub.database.SelectionIssue?>(null)
    private var totalsJob: Job? = null
    private fun displayTotals(tx: Long, rx: Long) {
        traffic = getString(R.string.traffic, android.text.format.Formatter.formatFileSize(this, tx),
            android.text.format.Formatter.formatFileSize(this, rx))
    }
    private var traffic by mutableStateOf("")
    private var titleText by mutableStateOf("")
    private var details by mutableStateOf<AutoSelectDetailsModel?>(null)
    private var loading by mutableStateOf(true)
    private var loadJob: Job? = null
    private var liveJob: Job? = null
    private var live by mutableStateOf<AutoSelectLiveFrame?>(null)
    private var connection: HubConnection? = null
    private var resumed = false
    private var boundMode: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(ComposeView(this).apply {
            setContent {
                HubTheme {
                    Surface {
                        if (editing) {
                            val operation = transfer
                            if (operation != null) SelectionPlacement(
                                androidx.lifecycle.ViewModelProvider(this@AutoSelectDetailsActivity)[SelectionEditorModel::class.java],
                                intent.getLongExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, 0L), operation) { finish() }
                            else AutoSelectEditor(androidx.lifecycle.ViewModelProvider(this@AutoSelectDetailsActivity)[SelectionEditorModel::class.java],
                                intent.getLongExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, 0L),
                                intent.getLongExtra("selectionSource", 0L).takeIf { it > 0 }) { finish() }
                            return@Surface
                        }
                        Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { finish() }) { Text(stringResource(android.R.string.cancel)) }
                                if (!loading && personal) Button(onClick = {
                                    startActivity(android.content.Intent(intent).putExtra("selectionEditor", true))
                                }) { Text(stringResource(R.string.edit)) }
                            }
                            Text(stringResource(R.string.auto_select_details), style = MaterialTheme.typography.headlineSmall)
                            if (!loading && personal) {
                                Text(titleText, maxLines = 2)
                                sourceId?.let { source ->
                                    TextButton(onClick = {
                                        DataStore.selectedGroup = source
                                        DataStore.editingGroup = source
                                        startActivity(android.content.Intent(this@AutoSelectDetailsActivity,
                                            com.niefigger.hub.ui.MainActivity::class.java)
                                            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                            .putExtra("openSelectionSource", true))
                                        finish()
                                    }) { Text(stringResource(R.string.as_sub_open)) }
                                }
                                Text(traffic)
                                Row(Modifier.fillMaxWidth()) {
                                    com.niefigger.hub.database.SelectionTransfer.values().forEach { action ->
                                        TextButton(modifier = Modifier.weight(1f), onClick = {
                                            startActivity(android.content.Intent(intent).putExtra("selectionTransfer", action.name))
                                        }) { Text(stringResource(if (action == com.niefigger.hub.database.SelectionTransfer.COPY)
                                            R.string.ase_copy else if (sourceId != null) R.string.as_sub_storage else R.string.ase_move)) }
                                    }
                                }
                                issue?.let { Text(stringResource(issueText(it)), color = MaterialTheme.colorScheme.error) }
                            }
                            val model = details
                            if (loading) {
                                CircularProgressIndicator()
                            } else if (model == null) {
                                Text(stringResource(R.string.auto_select_details_unavailable))
                            } else {
                                LazyColumn(Modifier.weight(1f).fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        Text(stringResource(if (personal) R.string.ase_mine else R.string.ase_provider))
                                        if (!personal) Text(stringResource(R.string.auto_select_read_only))
                                        Text(stringResource(R.string.auto_select_strategy, when (model.strategy) {
                                            "weightedRandom" -> stringResource(R.string.as_weighted_random)
                                            "weightedRoundRobin" -> stringResource(R.string.as_weighted_round)
                                            else -> model.strategy
                                        }))
                                        Text(stringResource(R.string.auto_select_observer,
                                            model.observer.ifEmpty { stringResource(R.string.auto_select_observer_none) }))
                                        if (model.observer.isNotEmpty()) {
                                            Text(stringResource(R.string.auto_select_interval,
                                                model.interval ?: stringResource(R.string.auto_select_default_value)))
                                            Text(stringResource(R.string.auto_select_timeout,
                                                model.timeout ?: stringResource(R.string.auto_select_default_value)))
                                            model.sampling?.let { Text(stringResource(R.string.auto_select_sampling, it)) }
                                        }
                                        Text(stringResource(R.string.auto_select_fail_closed))
                                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                        Text(stringResource(R.string.auto_select_member_count, model.protocols.size),
                                            style = MaterialTheme.typography.titleMedium)
                                        val frame = live
                                        if (frame == null) {
                                            Text(stringResource(R.string.auto_select_live_unavailable),
                                                style = MaterialTheme.typography.bodySmall)
                                        } else {
                                            Text(stringResource(R.string.auto_select_live_state, stringResource(liveStateLabel(frame.state))))
                                            Text(stringResource(R.string.auto_select_pool_counts, frame.tcpCount, frame.udpCount))
                                            Text(stringResource(R.string.auto_select_pool_explanation),
                                                style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    itemsIndexed(model.protocols) { index, protocol ->
                                        Card(Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp)) {
                                                Text(stringResource(R.string.auto_select_member_index, index + 1))
                                                Text(protocol, style = MaterialTheme.typography.bodySmall)
                                                model.weights?.get(index)?.let { weight ->
                                                    Text(stringResource(R.string.as_member_weight, weight))
                                                }
                                                live?.members?.getOrNull(index)?.let { member ->
                                                    Text(stringResource(liveStateLabel(member.state)))
                                                    member.delayMs?.let { Text(stringResource(R.string.auto_select_delay_ms, it)) }
                                                    member.deviationMs?.let { Text(stringResource(R.string.auto_select_deviation_ms, it)) }
                                                    if (member.samples > 0) Text(stringResource(R.string.auto_select_sample_results, member.samples, member.failures))
                                                    member.lastCheck?.let { Text(stringResource(R.string.auto_select_last_check, it), style = MaterialTheme.typography.bodySmall) }
                                                    if (member.tcp || member.udp) Text(stringResource(R.string.auto_select_pool_member,
                                                        listOfNotNull("TCP".takeIf { member.tcp }, "UDP".takeIf { member.udp }).joinToString(" / ")),
                                                        color = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        if (editing) return
        personal = false
        issue = null
        loadJob?.cancel()
        details = null
        loading = true
        val id = intent.getLongExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, 0L)
        loadJob = lifecycleScope.launch {
            try {
                val entity = withContext(Dispatchers.IO) { if (id <= 0) null else HubDatabase.proxyDao.getById(id) }
                if (entity != null) {
                    personal = entity.type == com.niefigger.hub.database.ProxyEntity.TYPE_USER_AUTO_SELECT
                    titleText = entity.displayName()
                    displayTotals(entity.tx, entity.rx)
                    if (personal && DataStore.serviceMode in listOf(Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY,
                            Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)) {
                        totalsJob = lifecycleScope.launch {
                            com.niefigger.hub.database.UserAutoSelectStore.totals(id, entity.uuid)
                                .distinctUntilChanged().collect { totals ->
                                    if (totals != null && isActive) displayTotals(totals.tx, totals.rx)
                                }
                        }
                    }
                    if (personal) {
                        val info = withContext(Dispatchers.IO) {
                        com.niefigger.hub.database.UserAutoSelectStore.details(java.util.UUID.fromString(entity.uuid))
                        }
                        sourceId = info.source
                        issue = info.issue
                    }
                    details = withContext(Dispatchers.IO) { AutoSelectDetailsModel.from(entity) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                details = null
            }
            loading = false
            restartLive()
        }
    }

    override fun onResume() {
        super.onResume()
        if (editing) return
        resumed = true
        attachLive()
    }

    private fun attachLive() {
        if (!resumed || connection != null) return
        val mode = DataStore.serviceMode
        val current = HubConnection(HubConnection.CONNECTION_ID_AUTO_SELECT_DETAILS, true)
        connection = current
        boundMode = mode
        try {
            current.connect(this, object : HubConnection.Callback {
                override fun onServiceConnected(service: IHubService) {
                    if (connection === current) restartLive()
                }

                override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
                    if (connection !== current) return
                    stopLive()
                    if (state.connected) restartLive()
                }

                override fun cbTrafficUpdate(data: com.niefigger.hub.aidl.TrafficData) {
                    if (resumed && connection === current && personal && boundMode == DataStore.serviceMode &&
                        details?.liveIdentity?.profileId == data.id) displayTotals(data.tx, data.rx)
                }

                override fun cbSelectorUpdate(id: Long) {
                    if (connection === current) restartLive()
                }

                override fun onServiceDisconnected() {
                    if (connection === current) stopLive()
                }

                override fun onBinderDied() {
                    if (connection === current) stopLive()
                }
            })
        } catch (_: Exception) {
            detachLive()
        }
    }

    private fun stopLive() {
        liveJob?.cancel()
        liveJob = null
        live = null
    }

    private fun restartLive() {
        stopLive()
        val current = connection ?: return
        val binder = current.service ?: return
        val model = details ?: return
        if (!resumed || boundMode != DataStore.serviceMode) return
        liveJob = lifecycleScope.launch {
            while (isActive && resumed && connection === current && current.service === binder) {
                if (boundMode != DataStore.serviceMode) {
                    live = null
                    // Rebind on the next resume instead of sampling the wrong service.
                    break
                }
                val frame = try {
                    AutoSelectLiveReader.read(binder, model.liveIdentity)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!isActive || !resumed || connection !== current || current.service !== binder ||
                    details !== model || boundMode != DataStore.serviceMode) break
                live = frame
                delay(if (frame == null) 3000L else 2000L)
            }
        }
    }

    private fun detachLive() {
        stopLive()
        val previous = connection
        connection = null
        boundMode = null
        previous?.disconnect(this)
    }

    override fun onPause() {
        resumed = false
        detachLive()
        super.onPause()
    }

    override fun onStop() {
        totalsJob?.cancel()
        totalsJob = null
        loadJob?.cancel()
        details = null
        super.onStop()
    }
}

internal fun liveStateLabel(state: String): Int = when (state) {
    "running" -> R.string.auto_select_state_running
    "available" -> R.string.auto_select_state_available
    "unavailable" -> R.string.auto_select_state_unavailable
    "pending" -> R.string.auto_select_state_pending
    "expired" -> R.string.auto_select_state_expired
    "unmonitored" -> R.string.auto_select_state_unmonitored
    "paused" -> R.string.auto_select_state_paused
    else -> R.string.auto_select_state_inactive
}
