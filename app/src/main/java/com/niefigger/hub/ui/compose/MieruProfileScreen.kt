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
fun MieruProfileScreen(onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {
    var revision by remember { mutableStateOf(0) }
    var section by rememberSaveable { mutableStateOf("") }
    val valid = remember(revision, DataStore.profileCacheStore.observableRevision) {
        DataStore.serverAddress.isNotBlank() && DataStore.serverPort in 1..65535 &&
        DataStore.serverProtocol in listOf("TCP","UDP") && DataStore.serverUsername.isNotBlank() && DataStore.serverPassword.isNotEmpty() && (DataStore.serverProtocol != "UDP" || DataStore.serverMTU > 0)
    }
    androidx.activity.compose.BackHandler(section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = profileSectionTitle(section.ifEmpty { "Mieru" }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, extraActions = {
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
                val sections = listOf("General" to context.getString(R.string.profile_server_and_transport), "Authentication" to context.getString(R.string.profile_username_and_password), "Advanced" to context.getString(R.string.profile_transport_mtu))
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
                            ProfileChoices(listOf("TCP" to "TCP","UDP" to "UDP"),DataStore.serverProtocol) { DataStore.serverProtocol = it; revision++ }
                        }
                        "Authentication" -> {
                            SimpleField(stringResource(R.string.username),DataStore.serverUsername) { DataStore.serverUsername = it; revision++ }
                            SimpleField(stringResource(R.string.password),DataStore.serverPassword,true) { DataStore.serverPassword = it; revision++ }
                        }
                        "Advanced" -> {
                            if (DataStore.serverProtocol == "UDP") {
                                var mtu by rememberSaveable { mutableStateOf(DataStore.serverMTU.toString()) }
                                SimpleField("MTU",mtu) { mtu = it; DataStore.serverMTU = it.toIntOrNull() ?: 0; revision++ }
                                TextButton(onClick = { mtu = "1400"; DataStore.serverMTU = 1400; revision++ }) { Text(stringResource(R.string.profile_reset_mtu_to_1400)) }
                            } else Text(stringResource(R.string.profile_mtu_is_available_for_udp_transport))
                            Text(stringResource(R.string.profile_mieru_native_core),style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (!valid) Text(stringResource(R.string.profile_check_server_and_connection_settings),color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
