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
fun SshProfileScreen(onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = DataStore.profileCacheStore
    var revision by remember { mutableStateOf(0) }
    var section by rememberSaveable { mutableStateOf("") }
    fun read(key: String) = store.getString(key,"").orEmpty()
    fun write(key: String,value: String) { store.putString(key,value); revision++ }
    var importError by remember { mutableStateOf("") }
    val importKey = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val buffer = ByteArray(65537)
                    var size = 0
                    while (size < buffer.size) {
                        val count = stream.read(buffer, size, buffer.size - size)
                        if (count <= 0) break
                        size += count
                    }
                    require(size in 1..65536) { "Invalid key file size" }
                    String(buffer, 0, size, Charsets.UTF_8)
                } ?: error("Cannot read key")
            }.onSuccess { key ->
                if (key.contains("PRIVATE KEY-----")) {
                    DataStore.serverPrivateKey = key
                    write("privateKeyPath","")
                    importError = ""
                } else importError = context.getString(R.string.ssh_key_unsupported)
            }.onFailure { importError = context.getString(R.string.ssh_key_read_failed) }
        }
    }
    val auth = remember(revision, DataStore.profileCacheStore.observableRevision) { DataStore.serverAuthType }
    val valid = remember(revision, DataStore.profileCacheStore.observableRevision) {
        DataStore.serverAddress.isNotBlank() && DataStore.serverPort in 1..65535 &&
        DataStore.serverUsername.isNotBlank() && auth in 0..2 &&
        (auth != 1 || DataStore.serverPassword.isNotEmpty()) &&
        (read("clientVersion").isBlank() || (read("clientVersion").startsWith("SSH-2.0-") && !read("clientVersion").contains('\n') && !read("clientVersion").contains('\r'))) &&
        (auth != 2 || (DataStore.serverPrivateKey.isNotBlank() xor read("privateKeyPath").isNotBlank())) &&
        runCatching { com.niefigger.hub.fmt.v2ray.applyClientDialer(read("outboundDialer"),"",mutableMapOf()) }.isSuccess
    }
    androidx.activity.compose.BackHandler(section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = profileSectionTitle(section.ifEmpty { "SSH" }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, extraActions = {
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = onSave, enabled = valid) { Text(stringResource(R.string.editor_save)) }
            Box {
                IconButton(onClick = { expanded = true }) { Text("⋮") }
                DropdownMenu(expanded, { expanded = false }) { menuItems.forEach { (label, action) -> DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; action() }) } }
            }
        })
        LazyColumn(Modifier.weight(1f),contentPadding = PaddingValues(16.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (section.isEmpty()) {
                val sections = listOf("General" to context.getString(R.string.profile_server_and_username),"Authentication" to context.getString(R.string.profile_password_or_private_key),"Security" to context.getString(R.string.profile_host_key_and_ssh_algorithms),"Advanced" to context.getString(R.string.profile_dialer_options))
                items(sections.size) { i ->
                    val (label,detail) = sections[i]
                    Card(onClick = { section = label },modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(20.dp)) {
                            Column(Modifier.weight(1f)) { Text(profileSectionTitle(label), style = MaterialTheme.typography.titleLarge); Text(detail) }
                            Text("›",style = MaterialTheme.typography.headlineMedium)
                        }
                    }
                }
                item { Button(onClick = onSave,enabled = valid,modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_save_profile)) } }
            } else item {
                // Read revision inside the section so cache-backed controls refresh after edits.
                val current = revision
                key(section) {
                    SimpleSection(profileSectionTitle(section)) {
                        when(section) {
                            "General" -> {
                                SimpleField(stringResource(R.string.editor_profile_name),DataStore.profileName) { DataStore.profileName = it; revision++ }
                                SimpleField(stringResource(R.string.editor_server_address),DataStore.serverAddress) { DataStore.serverAddress = it; revision++ }
                                var port by rememberSaveable { mutableStateOf(DataStore.serverPort.toString()) }
                                SimpleField(stringResource(R.string.editor_server_port),port) { port = it; DataStore.serverPort = it.toIntOrNull() ?: 0; revision++ }
                                SimpleField(stringResource(R.string.username),DataStore.serverUsername) { DataStore.serverUsername = it; revision++ }
                            }
                            "Authentication" -> {
                                ProfileChoices(listOf("0" to stringResource(R.string.ssh_auth_type_none),"1" to stringResource(R.string.password),"2" to stringResource(R.string.editor_private_key)),auth.toString()) { DataStore.serverAuthType = it.toInt(); revision++ }
                                if (auth == 1) SimpleField(stringResource(R.string.password),DataStore.serverPassword,true) { DataStore.serverPassword = it; revision++ }
                                if (auth == 2) {
                                    SimpleField(stringResource(R.string.profile_private_key_pem),DataStore.serverPrivateKey,true) { DataStore.serverPrivateKey = it; revision++ }
                                    OutlinedButton(onClick = { importKey.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.profile_import_private_key_from_file)) }
                                    if (importError.isNotEmpty()) Text(importError,color = MaterialTheme.colorScheme.error)
                                    SimpleField(stringResource(R.string.profile_private_key_path),read("privateKeyPath")) { write("privateKeyPath",it) }
                                    SimpleField(stringResource(R.string.profile_private_key_passphrase),DataStore.serverPassword1,true) { DataStore.serverPassword1 = it; revision++ }
                                }
                            }
                            "Security" -> {
                                SimpleField(stringResource(R.string.profile_server_host_key),DataStore.serverCertificates) { DataStore.serverCertificates = it; revision++ }
                                Text(stringResource(R.string.profile_ssh_host_key_hint),style = MaterialTheme.typography.bodySmall)
                                if (DataStore.serverCertificates.isBlank()) Text(stringResource(R.string.profile_ssh_missing_host_key),color = MaterialTheme.colorScheme.error)
                                Text(stringResource(R.string.profile_ssh_export_warning),style = MaterialTheme.typography.bodySmall)
                                Text(stringResource(R.string.profile_ssh_algorithms_hint),style = MaterialTheme.typography.bodySmall)
                                SimpleField(stringResource(R.string.profile_client_version),read("clientVersion")) { write("clientVersion",it) }
                                SshAlgorithms(stringResource(R.string.profile_host_key_algorithms),read("hostKeyAlgorithms"),listOf("ssh-ed25519","ecdsa-sha2-nistp256","ecdsa-sha2-nistp384","ecdsa-sha2-nistp521","rsa-sha2-256","rsa-sha2-512")) { write("hostKeyAlgorithms",it) }
                                SshAlgorithms(stringResource(R.string.profile_cipher_algorithms),read("cipherAlgorithms"),listOf("aes128-ctr","aes192-ctr","aes256-ctr","aes128-gcm@openssh.com","aes256-gcm@openssh.com","chacha20-poly1305@openssh.com")) { write("cipherAlgorithms",it) }
                                SshAlgorithms(stringResource(R.string.profile_mac_algorithms),read("macAlgorithms"),listOf("hmac-sha2-256","hmac-sha2-512","hmac-sha2-256-etm@openssh.com","hmac-sha2-512-etm@openssh.com")) { write("macAlgorithms",it) }
                                SshAlgorithms(stringResource(R.string.profile_key_exchange_algorithms),read("kexAlgorithms"),listOf("curve25519-sha256","curve25519-sha256@libssh.org","ecdh-sha2-nistp256","ecdh-sha2-nistp384","ecdh-sha2-nistp521","diffie-hellman-group14-sha256")) { write("kexAlgorithms",it) }
                            }
                            "Advanced" -> VlessDialer(read("outboundDialer")) { write("outboundDialer",it) }
                        }
                        if (!valid) Text(stringResource(R.string.profile_ssh_invalid_settings),color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun SshAlgorithms(label: String, value: String, choices: List<String>, change: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val selected = value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    Text(label, style = MaterialTheme.typography.titleMedium)
    OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Text(if (selected.isEmpty()) stringResource(R.string.profile_core_default) else stringResource(R.string.profile_choices_selected, selected.size))
    }
    if (expanded) {
        choices.forEach { algorithm ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = algorithm in selected, onCheckedChange = { checked ->
                    change((if (checked) selected + algorithm else selected.filterNot { it == algorithm }).distinct().joinToString(","))
                })
                Text(algorithm, Modifier.weight(1f))
            }
        }
        SimpleField(stringResource(R.string.profile_custom_ordered_list),value,change = change)
        TextButton(onClick = { change("") }) { Text(stringResource(R.string.profile_reset_to_core_default)) }
    }
}
