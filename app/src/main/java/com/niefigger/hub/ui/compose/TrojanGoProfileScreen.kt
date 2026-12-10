package com.niefigger.hub.ui.compose

import androidx.compose.ui.res.stringResource
import com.niefigger.hub.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.niefigger.hub.database.DataStore

@Composable
fun TrojanGoProfileScreen(onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {
    var revision by remember { mutableStateOf(0) }
    var section by rememberSaveable { mutableStateOf("") }
    val valid = remember(revision, DataStore.profileCacheStore.observableRevision) {
        DataStore.serverAddress.isNotBlank() && DataStore.serverPort in 1..65535 &&
        DataStore.serverNetwork in listOf("original","ws") && DataStore.serverPassword.isNotEmpty() &&
        (DataStore.serverNetwork != "ws" || DataStore.serverPath.startsWith("/")) &&
        (DataStore.serverEncryption == "none" || (DataStore.serverEncryption == "ss" && DataStore.serverMethod in listOf("aes-128-gcm","aes-256-gcm","chacha20-ietf-poly1305") && DataStore.serverPassword1.isNotEmpty()))
    }
    androidx.activity.compose.BackHandler(section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = profileSectionTitle(section.ifEmpty { "Trojan-Go" }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, extraActions = {
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = onSave, enabled = valid) { Text(stringResource(R.string.editor_save)) }
            Box {
                IconButton(onClick = { expanded = true }) { Text("⋮") }
                DropdownMenu(expanded, { expanded = false }) { menuItems.forEach { (label, action) -> DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; action() }) } }
            }
        })
        val context = androidx.compose.ui.platform.LocalContext.current
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (section.isEmpty()) {
                val sections = listOf("General" to context.getString(R.string.profile_server_and_transport), "Transport" to context.getString(R.string.profile_tcp_and_websocket), "Security" to context.getString(R.string.profile_tls_and_encryption), "Advanced" to context.getString(R.string.profile_engine_information))
                items(sections.size) { i ->
                    val (label, detail) = sections[i]
                    Card(onClick = { section = label }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(20.dp)) {
                            Column(Modifier.weight(1f)) { Text(profileSectionTitle(label), style = MaterialTheme.typography.titleLarge); Text(detail) }
                            Text("›", style = MaterialTheme.typography.headlineMedium)
                        }
                    }
                }
                item { Button(onClick = onSave, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_save_profile)) } }
            } else item {
                val current = revision
                SimpleSection(profileSectionTitle(section)) {
                    when(section) {
                        "General" -> {
                            SimpleField(stringResource(R.string.editor_profile_name),DataStore.profileName) { DataStore.profileName = it; revision++ }
                            SimpleField(stringResource(R.string.editor_server_address),DataStore.serverAddress) { DataStore.serverAddress = it; revision++ }
                            var port by rememberSaveable { mutableStateOf(DataStore.serverPort.toString()) }
                            SimpleField(stringResource(R.string.editor_server_port),port) { port = it; DataStore.serverPort = it.toIntOrNull() ?: 0; revision++ }
                            SimpleField(stringResource(R.string.password),DataStore.serverPassword,true) { DataStore.serverPassword = it; revision++ }
                        }
                        "Transport" -> {
                            ProfileChoices(listOf("original" to "TCP","ws" to "WebSocket"),DataStore.serverNetwork) { DataStore.serverNetwork = it; revision++ }
                            if (DataStore.serverNetwork == "ws") {
                                SimpleField("Host",DataStore.serverHost) { DataStore.serverHost = it; revision++ }
                                SimpleField("Path",DataStore.serverPath) { DataStore.serverPath = it; revision++ }
                            }
                        }
                        "Security" -> {
                            SimpleField(stringResource(R.string.editor_server_name_sni),DataStore.serverSNI) { DataStore.serverSNI = it; revision++ }
                            SimpleToggle(stringResource(R.string.editor_allow_insecure_connections),DataStore.serverAllowInsecure) { DataStore.serverAllowInsecure = it; revision++ }
                            if (DataStore.serverAllowInsecure) Text(stringResource(R.string.profile_tls_certificate_verification_is_disabled),color = MaterialTheme.colorScheme.error)
                            ProfileChoices(listOf("none" to stringResource(R.string.ssh_auth_type_none),"ss" to "Shadowsocks"),DataStore.serverEncryption) {
                                DataStore.serverEncryption = it
                                if (it == "ss" && DataStore.serverMethod !in listOf("aes-128-gcm","aes-256-gcm","chacha20-ietf-poly1305")) DataStore.serverMethod = "aes-128-gcm"
                                revision++
                            }
                            if (DataStore.serverEncryption == "ss") {
                                ProfileChoices(listOf("aes-128-gcm","aes-256-gcm","chacha20-ietf-poly1305").map { it to it },DataStore.serverMethod) { DataStore.serverMethod = it; revision++ }
                                SimpleField(stringResource(R.string.profile_shadowsocks_password),DataStore.serverPassword1,true) { DataStore.serverPassword1 = it; revision++ }
                            }
                        }
                        "Advanced" -> {
                            val native = DataStore.serverEncryption == "none" && DataStore.serverNetwork in listOf("original", "ws")
                            Text(if (native) stringResource(R.string.profile_trojan_go_native_core) else stringResource(R.string.profile_trojan_go_plugin_required),style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.profile_trojan_go_reserved_options),style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (!valid) Text(stringResource(R.string.profile_check_server_and_connection_settings),color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
