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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.niefigger.hub.database.DataStore

@Composable
fun SimpleProxyScreen(shadowsocks: Boolean, onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {
    val store = DataStore.profileCacheStore
    var revision by remember { mutableIntStateOf(0) }
    var section by rememberSaveable { mutableStateOf("") }
    val version = remember(revision, DataStore.profileCacheStore.observableRevision) { if (shadowsocks) 2 else DataStore.serverProtocolInt }
    val name = remember(revision, DataStore.profileCacheStore.observableRevision) { if (shadowsocks) store.getString("name", "").orEmpty() else DataStore.profileName }
    val address = remember(revision, DataStore.profileCacheStore.observableRevision) { if (shadowsocks) store.getString("serverAddress", "").orEmpty() else DataStore.serverAddress }
    val port = remember(revision, DataStore.profileCacheStore.observableRevision) { if (shadowsocks) store.getString("serverPort", "").orEmpty() else DataStore.serverPort.toString() }
    val method = remember(revision, DataStore.profileCacheStore.observableRevision) { store.getString("method", "").orEmpty() }
    val password = remember(revision, DataStore.profileCacheStore.observableRevision) { if (shadowsocks) store.getString("password", "").orEmpty() else DataStore.serverPassword }
    val dialerValid = runCatching { com.niefigger.hub.fmt.v2ray.applyClientDialer(store.getString("outboundDialer","").orEmpty(), store.getString("outboundNetwork","").orEmpty(), mutableMapOf()) }.isSuccess
    val mux = shadowsocks && store.getBoolean("enableMux",false)
    val muxValid = !mux || (!store.getBoolean("sUoT",false) && listOf("muxConcurrency","muxMaxConnections","muxMinStreams").all { store.getString(it,"").orEmpty().toIntOrNull()?.let { n -> n >= 0 } == true } && (!store.getBoolean("muxBrutal",false) || listOf("muxBrutalUp","muxBrutalDown").all { store.getString(it,"").orEmpty().toIntOrNull()?.let { n -> n > 0 } == true }))
    val valid = muxValid && dialerValid && address.isNotBlank() && port.toIntOrNull()?.let { it in 1..65535 } == true && (!shadowsocks || (method.isNotBlank() && (method == "none" || password.isNotBlank())))
    val title = if (shadowsocks) "Shadowsocks" else when(version) { 0 -> "SOCKS4"; 1 -> "SOCKS4A"; else -> "SOCKS5" }
    fun write(key: String, value: String) { store.putString(key,value); revision++ }
    androidx.activity.compose.BackHandler(section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = profileSectionTitle(section.ifEmpty { title }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, content = {
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = onSave, enabled = valid) { Text(stringResource(R.string.editor_save)) }
            Box {
                IconButton(onClick = { expanded = true }) { Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_baseline_more_vert_24), stringResource(R.string.ui_more_options)) }
                DropdownMenu(expanded, { expanded = false }) { menuItems.forEach { (label, action) -> DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; action() }) } }
            }
        })
        val context = androidx.compose.ui.platform.LocalContext.current
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (section.isEmpty()) {
                val sections = listOf("General" to context.getString(R.string.profile_server_and_protocol), "Authentication" to (if (shadowsocks) method else context.getString(R.string.profile_credentials)), "Advanced" to (if (shadowsocks) context.getString(R.string.profile_plugin_udp_and_dialer) else context.getString(R.string.profile_udp_and_dialer_options))) + if (shadowsocks) listOf("Multiplex" to (if (mux) context.getString(R.string.sc_ui_enabled) else context.getString(R.string.sc_ui_disabled))) else emptyList()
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
            }
            if (section == "General") item {
                SimpleSection(stringResource(R.string.server_address)) {
                    SimpleField(stringResource(R.string.editor_profile_name),name) { if (shadowsocks) write("name",it) else { DataStore.profileName = it; revision++ } }
                    SimpleField(stringResource(R.string.editor_server_address),address) { if (shadowsocks) write("serverAddress",it) else { DataStore.serverAddress = it; revision++ } }
                    if (shadowsocks) SimpleField(stringResource(R.string.editor_server_port),port) { write("serverPort",it) }
                    else {
                        var draft by rememberSaveable { mutableStateOf(port) }
                        SimpleField(stringResource(R.string.editor_server_port),draft) { draft = it; DataStore.serverPort = it.toIntOrNull() ?: 0; revision++ }
                    }
                    if (!shadowsocks) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("SOCKS4","SOCKS4A","SOCKS5").forEachIndexed { i, label ->
                            FilterChip(selected = version == i, onClick = { DataStore.serverProtocolInt = i; revision++ }, label = { Text(label) })
                        }
                    }
                }
            }
            if (section == "Authentication") item {
                SimpleSection(profileSectionTitle("Authentication")) {
                    if (shadowsocks) {
                        val methods = listOf("none","aes-128-gcm","aes-192-gcm","aes-256-gcm","chacha20-ietf-poly1305","xchacha20-ietf-poly1305","2022-blake3-aes-128-gcm","2022-blake3-aes-256-gcm","2022-blake3-chacha20-poly1305","aes-128-ctr","aes-192-ctr","aes-256-ctr","aes-128-cfb","aes-192-cfb","aes-256-cfb","rc4-md5","chacha20-ietf","xchacha20")
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(method.ifBlank { stringResource(R.string.profile_select_encryption_method) }) }
                            DropdownMenu(expanded, { expanded = false }) { methods.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { write("method",m); expanded = false }) } }
                        }
                    } else SimpleField(if (version == 2) stringResource(R.string.username) else stringResource(R.string.uuid),DataStore.serverUsername) { DataStore.serverUsername = it; revision++ }
                    if (shadowsocks || version == 2) SimpleField(stringResource(R.string.password),password,true) { if (shadowsocks) write("password",it) else { DataStore.serverPassword = it; revision++ } }
                }
            }
            if (section == "Multiplex" && shadowsocks) item {
                SimpleSection(profileSectionTitle("Multiplex")) {
                    SimpleToggle(stringResource(R.string.editor_enable_multiplex),mux) {
                        store.putBoolean("enableMux",it)
                        if (it) store.putBoolean("sUoT",false)
                        revision++
                    }
                    if (mux) {
                        ProfileChoices(listOf("0" to "h2mux","1" to "smux","2" to "yamux","3" to "rmux (experimental)"),store.getString("muxType","0").orEmpty()) { write("muxType",it) }
                        SimpleToggle("Padding",store.getBoolean("muxPadding",false)) { store.putBoolean("muxPadding",it); revision++ }
                        val connectionMode = listOf("muxMaxConnections","muxMinStreams").any { (store.getString(it,"0").orEmpty().toIntOrNull() ?: 0) > 0 }
                        if (!connectionMode) SimpleField(stringResource(R.string.editor_maximum_streams),store.getString("muxConcurrency","1").orEmpty()) { write("muxConcurrency",it) }
                        listOf("muxMaxConnections" to stringResource(R.string.editor_maximum_connections),"muxMinStreams" to stringResource(R.string.editor_minimum_streams)).forEach { (key,label) ->
                            SimpleField(label,store.getString(key,"0").orEmpty()) { write(key,it); if ((it.toIntOrNull() ?: 0) > 0) write("muxConcurrency","0") }
                        }
                        val brutal = store.getBoolean("muxBrutal",false)
                        SimpleToggle("TCP Brutal",brutal) { store.putBoolean("muxBrutal",it); revision++ }
                        if (brutal) {
                            SimpleField(stringResource(R.string.editor_upload_bandwidth_mbps),store.getString("muxBrutalUp","0").orEmpty()) { write("muxBrutalUp",it) }
                            SimpleField(stringResource(R.string.editor_download_bandwidth_mbps),store.getString("muxBrutalDown","0").orEmpty()) { write("muxBrutalDown",it) }
                        }
                        if (!muxValid) Text(stringResource(R.string.profile_check_multiplex_limits_and_bandwidth),color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (section == "Advanced") item {
                SimpleSection(stringResource(R.string.profile_dialer_options)) {
                    if (shadowsocks || version == 2) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("" to "TCP + UDP", "tcp" to "TCP", "udp" to "UDP").forEach { (value,label) ->
                            FilterChip(selected = store.getString("outboundNetwork","").orEmpty() == value, onClick = { write("outboundNetwork",value) }, label = { Text(label) })
                        }
                    } else Text(stringResource(R.string.profile_tcp_only))
                    VlessDialer(store.getString("outboundDialer","").orEmpty()) { write("outboundDialer",it) }
                    if (!dialerValid) Text(stringResource(R.string.profile_invalid_connection_options), color = MaterialTheme.colorScheme.error)
                }
            }
            if (section == "Advanced") item {
                SimpleSection(stringResource(R.string.profile_protocol_options)) {
                    if (shadowsocks) {
                        SimpleField(stringResource(R.string.plugin),store.getString("pluginName","").orEmpty()) { write("pluginName",it) }
                        SimpleField(stringResource(R.string.profile_plugin_options),store.getString("pluginConfig","").orEmpty()) { write("pluginConfig",it) }
                    }
                    if (shadowsocks || version == 2) Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(stringResource(R.string.profile_udp_over_tcp), Modifier.weight(1f))
                        Switch(store.getBoolean("sUoT",false), { store.putBoolean("sUoT",it); revision++ }, enabled = !mux)
                    } else Text(stringResource(R.string.profile_socks4_and_socks4a_support_tcp_only))
                }
            }
        }
    }
}
@Composable internal fun SimpleSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(title, style = MaterialTheme.typography.titleLarge); content() } }
}
@Composable internal fun SimpleField(label: String, value: String, secret: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value, change, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), maxLines = 6, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable internal fun SimpleToggle(label: String, value: Boolean, change: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text(label,Modifier.weight(1f)); Switch(value,change) }
}
