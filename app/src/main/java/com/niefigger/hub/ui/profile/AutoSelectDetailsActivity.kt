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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Separate from the mutable profile-editor cache; safe to open during a connection. */
class AutoSelectDetailsActivity : ThemedActivity() {
    private var details by mutableStateOf<AutoSelectDetailsModel?>(null)
    private var loading by mutableStateOf(true)
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(ComposeView(this).apply {
            setContent {
                HubTheme {
                    Surface {
                        Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton(onClick = { finish() }) { Text(stringResource(android.R.string.cancel)) }
                            Text(stringResource(R.string.auto_select_details), style = MaterialTheme.typography.headlineSmall)
                            val model = details
                            if (loading) {
                                CircularProgressIndicator()
                            } else if (model == null) {
                                Text(stringResource(R.string.auto_select_details_unavailable))
                            } else {
                                LazyColumn(Modifier.weight(1f).fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        Text(stringResource(R.string.auto_select_read_only))
                                        Text(stringResource(R.string.auto_select_strategy, model.strategy))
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
                                        Text(stringResource(R.string.auto_select_static_details),
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    itemsIndexed(model.protocols) { index, protocol ->
                                        Card(Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp)) {
                                                Text(stringResource(R.string.auto_select_member_index, index + 1))
                                                Text(protocol, style = MaterialTheme.typography.bodySmall)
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
        loadJob?.cancel()
        details = null
        loading = true
        val id = intent.getLongExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, 0L)
        loadJob = lifecycleScope.launch {
            try {
                details = withContext(Dispatchers.IO) {
                    if (id <= 0) null else HubDatabase.proxyDao.getById(id)?.let(AutoSelectDetailsModel::from)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                details = null
            }
            loading = false
        }
    }

    override fun onStop() {
        loadJob?.cancel()
        details = null
        super.onStop()
    }
}
