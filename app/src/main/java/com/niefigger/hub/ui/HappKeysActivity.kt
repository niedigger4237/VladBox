package com.niefigger.hub.ui

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.niefigger.hub.R
import com.niefigger.hub.subscription.keys.HappAuthorizedKey
import com.niefigger.hub.subscription.keys.HappLocalKeys
import com.niefigger.hub.ui.compose.HubTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HappKeysActivity : ThemedActivity() {
    private var pending: Pair<String, String>? = null
    private var busy by mutableStateOf(false)
    private var enabled by mutableStateOf(false)
    private var identifiers by mutableStateOf(emptyList<String>())
    private var message by mutableStateOf<Int?>(null)

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val request = pending
        pending = null
        busy = false
        if (uri != null && request != null) update {
            requireNotNull(contentResolver.openInputStream(uri)).use {
                HappLocalKeys.install(request.first, request.second, it)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(ComposeView(this).apply {
            setContent {
                HubTheme {
                    var slot by remember { mutableStateOf("") }
                    var origin by remember { mutableStateOf("") }
                    var consent by remember { mutableStateOf(false) }
                    var clear by remember { mutableStateOf(false) }
                    Surface {
                        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton(onClick = { finish() }) { Text(stringResource(android.R.string.cancel)) }
                            Text(stringResource(R.string.happ_local_keys_title), style = MaterialTheme.typography.headlineSmall)
                            if (Build.VERSION.SDK_INT < 23) {
                                Text(stringResource(R.string.happ_local_api))
                            } else {
                                Text(stringResource(R.string.happ_local_consent))
                                Row {
                                    Checkbox(consent, { consent = it }, enabled = !busy)
                                    Text(stringResource(R.string.happ_local_import_warning))
                                }
                                Text(stringResource(R.string.happ_local_count, identifiers.size))
                                identifiers.forEach { id ->
                                    TextButton(enabled = !busy, onClick = { slot = id; origin = "" }) { Text(id) }
                                }
                                Row {
                                    Switch(enabled, { value -> update { HappLocalKeys.setEnabled(value) } },
                                        enabled = !busy && (enabled || (consent && identifiers.isNotEmpty())))
                                    Text(stringResource(R.string.happ_local_enabled))
                                }
                                OutlinedTextField(slot, { slot = it }, enabled = !busy,
                                    label = { Text(stringResource(R.string.happ_local_slot)) },
                                    placeholder = { Text("crypt / crypt2 / crypt5:…") }, singleLine = true)
                                OutlinedTextField(origin, { origin = it }, enabled = !busy,
                                    label = { Text(stringResource(R.string.happ_local_origin)) }, singleLine = true)
                                val validSlot = runCatching { HappAuthorizedKey.slot(slot) }.isSuccess
                                val validOrigin = runCatching { HappAuthorizedKey.origin(origin) }.isSuccess
                                Button(enabled = !busy && consent && validSlot && validOrigin, onClick = {
                                    pending = HappAuthorizedKey.slot(slot) to HappAuthorizedKey.origin(origin)
                                    busy = true
                                    try { picker.launch("*/*") }
                                    catch (_: Exception) { pending = null; busy = false; message = R.string.happ_local_failed }
                                }) { Text(stringResource(R.string.happ_local_choose)) }
                                OutlinedButton(enabled = !busy && validSlot, onClick = {
                                    val id = HappAuthorizedKey.slot(slot)
                                    update { HappLocalKeys.remove(id) }
                                }) { Text(stringResource(R.string.happ_local_remove)) }
                                OutlinedButton(enabled = !busy, onClick = { clear = true }) {
                                    Text(stringResource(R.string.happ_local_clear))
                                }
                                message?.let { Text(stringResource(it)) }
                            }
                        }
                    }
                    if (clear) AlertDialog(onDismissRequest = { clear = false },
                        title = { Text(stringResource(R.string.happ_local_clear)) },
                        confirmButton = { TextButton(onClick = { clear = false; update { HappLocalKeys.clear() } }) {
                            Text(stringResource(android.R.string.ok))
                        } }, dismissButton = { TextButton(onClick = { clear = false }) {
                            Text(stringResource(android.R.string.cancel))
                        } })
                }
            }
        })
        if (Build.VERSION.SDK_INT >= 23) update(notify = false) {}
    }

    private fun update(notify: Boolean = true, action: () -> Unit) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                val state = withContext(Dispatchers.IO) {
                    val success = try { action(); true }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
                    Triple(success, HappLocalKeys.enabled(), HappLocalKeys.identifiers())
                }
                enabled = state.second
                identifiers = state.third
                message = if (!state.first) R.string.happ_local_failed else if (notify) R.string.happ_local_success else null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = R.string.happ_local_failed }
            finally { busy = false }
        }
    }
}
