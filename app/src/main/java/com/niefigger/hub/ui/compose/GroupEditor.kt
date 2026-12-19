package com.niefigger.hub.ui.compose

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.niefigger.hub.R
import com.niefigger.hub.GroupType
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.ui.GroupSettingsActivity
import com.niefigger.hub.ui.ProfileSelectActivity
import com.niefigger.hub.util.network.USER_AGENT
import okhttp3.HttpUrl.Companion.toHttpUrl
import com.niefigger.hub.subscription.resolve.SubscriptionResolver

fun installGroupEditor(activity: GroupSettingsActivity, host: ComposeView) {
    host.setContent {
        HubTheme {
            val revision by activity.editorRevision.collectAsState()
            var name by remember { mutableStateOf(DataStore.groupName) }
            var type by remember { mutableIntStateOf(DataStore.groupType) }
            var order by remember { mutableIntStateOf(DataStore.groupOrder) }
            var selector by remember { mutableStateOf(DataStore.groupIsSelector) }
            var link by remember { mutableStateOf(DataStore.subscriptionLink) }
            var resolve by remember { mutableStateOf(DataStore.subscriptionForceResolve) }
            var dedup by remember { mutableStateOf(DataStore.subscriptionDeduplication) }
            var connected by remember { mutableStateOf(DataStore.subscriptionUpdateWhenConnectedOnly) }
            var agent by remember { mutableStateOf(DataStore.subscriptionUserAgent) }
            var headers by remember { mutableStateOf(DataStore.subscriptionRequestHeaders) }
            var selection by remember { mutableIntStateOf(DataStore.subscriptionSelection) }
            var cleanup by remember { mutableIntStateOf(DataStore.subscriptionCleanup) }
            var responseFormat by remember { mutableIntStateOf(DataStore.subscriptionResponseFormat) }
            var sendId by remember { mutableStateOf(DataStore.subscriptionSendDeviceId) }
            var sendInfo by remember { mutableStateOf(DataStore.subscriptionSendDeviceInfo) }
            val validHeaders = com.niefigger.hub.subscription.http.SubscriptionRequestOptions.validHeaders(headers)
            var auto by remember { mutableStateOf(DataStore.subscriptionAutoUpdate) }
            var delay by remember { mutableStateOf(DataStore.subscriptionAutoUpdateDelay.toString()) }
            val validDelay = !auto || (delay.toIntOrNull() ?: 0) >= 15
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { activity.onBackPressedDispatcher.onBackPressed() }) {
                            Icon(painterResource(R.drawable.ic_navigation_close), stringResource(android.R.string.cancel))
                        }
                        Text(stringResource(R.string.group_settings), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (DataStore.editingId != 0L) {
                            IconButton(onClick = { activity.editorDelete() }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_action_delete),
                                    contentDescription = stringResource(R.string.delete),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        IconButton(onClick = { activity.editorSave() }, enabled = type != GroupType.SUBSCRIPTION || (validDelay && validHeaders)) {
                            Text("✓", style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        EditorField(R.string.group_name, name) { name = it; DataStore.groupName = it }
                        EditorChoice(R.string.group_type, activity.resources.getStringArray(R.array.group_types), activity.resources.getStringArray(R.array.int_array_2), type) { type = it; DataStore.groupType = it }
                        EditorChoice(R.string.group_order, activity.resources.getStringArray(R.array.group_orders), activity.resources.getStringArray(R.array.int_array_3), order) { order = it; DataStore.groupOrder = it }
                        EditorSwitch(R.string.use_selector, selector) { selector = it; DataStore.groupIsSelector = it }
                        key(revision) {
                            val entries = activity.resources.getStringArray(R.array.front_proxy_entry)
                            val values = activity.resources.getStringArray(R.array.front_proxy_value)
                            EditorChoice(R.string.front_proxy, entries, values, DataStore.frontProxyTmp) {
                                if (it == 3) activity.selectProfileForAddFront.launch(Intent(activity, ProfileSelectActivity::class.java))
                                else { DataStore.frontProxyTmp = it; activity.refreshEditor() }
                            }
                            EditorChoice(R.string.landing_proxy, entries, values, DataStore.landingProxyTmp) {
                                if (it == 3) activity.selectProfileForAddLanding.launch(Intent(activity, ProfileSelectActivity::class.java))
                                else { DataStore.landingProxyTmp = it; activity.refreshEditor() }
                            }
                        }
                        if (type == GroupType.SUBSCRIPTION) {
                            Text(stringResource(R.string.subscription_settings), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                            val encryptedHapp = com.niefigger.hub.subscription.parse.HappSubscriptionLink.isEncrypted(link)
                            val warning = if (encryptedHapp) stringResource(R.string.happ_local_import_warning)
                                else if (link.isBlank() || link.startsWith("content:")) null else runCatching {
                                if (link.contains("\n")) stringResource(R.string.profile_unexpected_new_line)
                                else if (SubscriptionResolver.resolve(link).toHttpUrl().scheme == "http") activity.getString(R.string.cleartext_http_warning) else null
                            }.getOrElse { stringResource(R.string.profile_invalid_url) }
                            OutlinedTextField(link, { link = it; DataStore.subscriptionLink = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.group_subscription_link)) }, isError = warning != null && !encryptedHapp, supportingText = { warning?.let { Text(it) } })
                            EditorChoice(R.string.subscription_response_format, activity.resources.getStringArray(R.array.subscription_response_formats), activity.resources.getStringArray(R.array.int_array_2), responseFormat) {
                                responseFormat = it; DataStore.subscriptionResponseFormat = it
                            }
                            Text(stringResource(R.string.subscription_response_format_summary), style = MaterialTheme.typography.bodySmall)
                            EditorChoice(R.string.as_sub_mode, activity.resources.getStringArray(R.array.as_sub_modes),
                                arrayOf("0","1","2","3","4"), selection) {
                                selection = it; DataStore.subscriptionSelection = it
                            }
                            EditorChoice(R.string.as_sub_remove, activity.resources.getStringArray(R.array.as_sub_cleanup),
                                arrayOf("0","1","2"), cleanup) {
                                cleanup = it; DataStore.subscriptionCleanup = it
                            }
                            Text(stringResource(R.string.as_sub_hint), style = MaterialTheme.typography.bodySmall)
                            EditorSwitch(R.string.force_resolve, resolve, R.string.force_resolve_sum) { resolve = it; DataStore.subscriptionForceResolve = it }
                            EditorSwitch(R.string.deduplication, dedup, R.string.deduplication_sum) { dedup = it; DataStore.subscriptionDeduplication = it }
                            Text(stringResource(R.string.update_settings), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                            EditorSwitch(R.string.update_when_connected_only, connected, R.string.update_when_connected_only_sum) { connected = it; DataStore.subscriptionUpdateWhenConnectedOnly = it }
                            Text(stringResource(R.string.subscription_http_request), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                            OutlinedTextField(agent, { agent = it; DataStore.subscriptionUserAgent = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.subscription_user_agent)) }, placeholder = { Text(USER_AGENT) })
                            OutlinedTextField(headers, { headers = it; DataStore.subscriptionRequestHeaders = it }, Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.subscription_request_headers)) },
                                isError = !validHeaders, supportingText = { Text(stringResource(if (validHeaders) R.string.subscription_headers_hint else R.string.subscription_headers_invalid)) })
                            EditorSwitch(R.string.subscription_send_device_id, sendId, R.string.subscription_send_device_id_summary) { sendId = it; DataStore.subscriptionSendDeviceId = it }
                            EditorSwitch(R.string.subscription_send_device_info, sendInfo, R.string.subscription_send_device_info_summary) { sendInfo = it; DataStore.subscriptionSendDeviceInfo = it }
                            Text(stringResource(R.string.update_settings), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                            EditorSwitch(R.string.auto_update, auto) { auto = it; DataStore.subscriptionAutoUpdate = it }
                            OutlinedTextField(delay, { delay = it; it.toIntOrNull()?.takeIf { n -> n >= 15 }?.let { n -> DataStore.subscriptionAutoUpdateDelay = n } }, Modifier.fillMaxWidth(), enabled = auto, isError = !validDelay, label = { Text(stringResource(R.string.auto_update_delay)) }, supportingText = { if (!validDelay) Text("≥ 15") }, singleLine = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun EditorField(label: Int, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true)
}

@Composable private fun EditorSwitch(label: Int, checked: Boolean, summary: Int? = null, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label))
            summary?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked, change)
    }
}

@Composable private fun EditorChoice(label: Int, entries: Array<String>, values: Array<String>, selected: Int, change: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(entries.getOrNull(values.indexOf(selected.toString())) ?: selected.toString())
            }
            DropdownMenu(expanded, { expanded = false }) {
                entries.forEachIndexed { index, entry ->
                    DropdownMenuItem(text = { Text(entry) }, onClick = {
                        expanded = false
                        values.getOrNull(index)?.toIntOrNull()?.let(change)
                    })
                }
            }
        }
    }
}
