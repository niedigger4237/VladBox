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
fun NaiveProfileScreen(onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {
    var revision by remember { mutableStateOf(0) }
    var section by rememberSaveable { mutableStateOf("") }
    val valid = remember(revision, DataStore.profileCacheStore.observableRevision) {
        DataStore.serverAddress.isNotBlank() && DataStore.serverPort in 1..65535 &&
        DataStore.serverProtocol in listOf("https","quic") && DataStore.serverInsecureConcurrency >= 0
    }
    androidx.activity.compose.BackHandler(section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = profileSectionTitle(section.ifEmpty { "NaiveProxy" }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, extraActions = {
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
                val sections = listOf("General" to context.getString(R.string.profile_server_and_transport), "Authentication" to context.getString(R.string.profile_username_and_password), "Security" to context.getString(R.string.profile_server_name_and_certificate), "Advanced" to context.getString(R.string.profile_headers_and_connection_options))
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
                SimpleSection(profileSectionTitle(section)) {
                    when(section) {
                        "General" -> {
                            SimpleField(stringResource(R.string.editor_profile_name),DataStore.profileName) { DataStore.profileName = it; revision++ }
                            SimpleField(stringResource(R.string.editor_server_address),DataStore.serverAddress) { DataStore.serverAddress = it; revision++ }
                            var port by rememberSaveable { mutableStateOf(DataStore.serverPort.toString()) }
                            SimpleField(stringResource(R.string.editor_server_port),port) { port = it; DataStore.serverPort = it.toIntOrNull() ?: 0; revision++ }
                            ProfileChoices(listOf("https" to "HTTPS","quic" to "QUIC"),DataStore.serverProtocol) { DataStore.serverProtocol = it; revision++ }
                        }
                        "Authentication" -> {
                            SimpleField(stringResource(R.string.username),DataStore.serverUsername) { DataStore.serverUsername = it; revision++ }
                            SimpleField(stringResource(R.string.password),DataStore.serverPassword,true) { DataStore.serverPassword = it; revision++ }
                        }
                        "Security" -> {
                            SimpleField(stringResource(R.string.editor_server_name_sni),DataStore.serverSNI) { DataStore.serverSNI = it; revision++ }
                            SimpleField(stringResource(R.string.editor_ca_certificate_pem),DataStore.serverCertificates) { DataStore.serverCertificates = it; revision++ }
                            Text(stringResource(R.string.profile_ca_certificate_hint),style = MaterialTheme.typography.bodySmall)
                        }
                        "Advanced" -> {
                            SimpleField(stringResource(R.string.profile_extra_http_headers),DataStore.serverHeaders) { DataStore.serverHeaders = it; revision++ }
                            var concurrency by rememberSaveable { mutableStateOf(DataStore.serverInsecureConcurrency.toString()) }
                            SimpleField(stringResource(R.string.profile_insecure_concurrency),concurrency) { concurrency = it; DataStore.serverInsecureConcurrency = it.toIntOrNull() ?: -1; revision++ }
                            Text(stringResource(R.string.profile_naive_concurrency_hint),style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.profile_memory_profile), style = MaterialTheme.typography.titleMedium)
                            ProfileChoices(listOf("automatic" to stringResource(R.string.tun_address_automatic), "low_memory" to stringResource(R.string.profile_low_memory)),
                                DataStore.profileCacheStore.getString("naiveMemoryProfile") ?: "automatic") {
                                DataStore.profileCacheStore.putString("naiveMemoryProfile",it); revision++
                            }
                            Text(stringResource(R.string.profile_naive_memory_hint),style = MaterialTheme.typography.bodySmall)
                            SimpleToggle(stringResource(R.string.profile_udp_over_tcp),DataStore.profileCacheStore.getBoolean("sUoT",false)) { DataStore.profileCacheStore.putBoolean("sUoT",it); revision++ }
                            Text(stringResource(R.string.profile_naive_udp_hint),style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (!valid) Text(stringResource(R.string.profile_check_server_and_connection_settings),color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
