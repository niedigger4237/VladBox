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
fun QuicProfileScreen(tuic: Boolean, onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>>) {
    val store = DataStore.profileCacheStore
    var revision by remember { mutableStateOf(0) }
    var section by rememberSaveable { mutableStateOf("") }
    val version = remember(revision, DataStore.profileCacheStore.observableRevision) { DataStore.protocolVersion }
    val hy2 = !tuic && version == 2
    val prefix = if (tuic) "tuic" else "hy2"
    val title = if (tuic) "TUIC" else "Hysteria $version"
    val valid = remember(revision, DataStore.profileCacheStore.observableRevision) {
        val optionsValid = runCatching {
            com.niefigger.hub.fmt.v2ray.applyClientDialer(store.getString("outboundDialer","").orEmpty(), "", mutableMapOf())
            com.niefigger.hub.fmt.applyQuicTlsOptions(store.getString("quicTlsOptions","").orEmpty(), mutableMapOf())
        }.isSuccess
        optionsValid && DataStore.serverAddress.isNotBlank() && if (tuic) {
            DataStore.serverPort in 1..65535 && !(DataStore.serverUDPRelayMode == "quic" && store.getBoolean("tuicUdpOverStream",false)) && runCatching { java.util.UUID.fromString(DataStore.serverUsername) }.isSuccess
        } else {
            DataStore.serverPorts.split(",").all { part ->
                val ends = part.trim().split("-", ":")
                ends.size in 1..2 && ends.all { (it.toIntOrNull() ?: 0) in 1..65535 } &&
                    (ends.size == 1 || ends.first().toInt() <= ends.last().toInt())
            } && (!hy2 || DataStore.serverPassword.isNotBlank())
        }
    }
    androidx.activity.compose.BackHandler(section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = profileSectionTitle(section.ifEmpty { title }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, extraActions = {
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
                val sections = listOf("General" to context.getString(R.string.profile_server_and_authentication), "Security" to context.getString(R.string.profile_tls_and_certificates), "Transport" to context.getString(R.string.profile_bandwidth_and_congestion), "Advanced" to context.getString(R.string.profile_quic_and_connection_options))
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
            item {
                if (section.isNotEmpty()) SimpleSection(profileSectionTitle(section)) {
                    @Composable fun field(label: String, value: String, secret: Boolean = false, change: (String) -> Unit) {
                        SimpleField(label, value, secret) { change(it); revision++ }
                    }
                    @Composable fun toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
                        SimpleToggle(label, value) { change(it); revision++ }
                    }
                    @Composable fun extra(key: String, label: String) {
                        field(label, store.getString(key, "").orEmpty()) { store.putString(key,it) }
                    }
                    @Composable fun flag(key: String, label: String) {
                        toggle(label, store.getBoolean(key,false)) { store.putBoolean(key,it) }
                    }
                    @Composable fun number(label: String, value: Int, change: (Int) -> Unit) {
                        var draft by rememberSaveable { mutableStateOf(value.toString()) }
                        field(label,draft) { draft = it; change(it.toIntOrNull() ?: 0) }
                    }
                    @Composable fun choices(values: List<Pair<String,String>>, current: String, change: (String)->Unit) {
                        ProfileChoices(values,current) { change(it); revision++ }
                    }
                    when(section) {
                        "General" -> {
                            if (!tuic) choices(listOf("1" to "Hysteria 1","2" to "Hysteria 2"),version.toString()) { DataStore.protocolVersion = it.toInt() }
                            field(stringResource(R.string.editor_profile_name),DataStore.profileName) { DataStore.profileName = it }
                            field(stringResource(R.string.editor_server_address),DataStore.serverAddress) { DataStore.serverAddress = it }
                            if (tuic) {
                                number(stringResource(R.string.editor_server_port),DataStore.serverPort) { DataStore.serverPort = it }
                                field("UUID",DataStore.serverUsername) { DataStore.serverUsername = it }
                            } else {
                                field(stringResource(R.string.profile_server_ports),DataStore.serverPorts) { DataStore.serverPorts = it }
                                if (!hy2) choices(listOf("0" to stringResource(R.string.ssh_auth_type_none),"1" to stringResource(R.string.profile_string),"2" to "Base64"),DataStore.serverAuthType.toString()) { DataStore.serverAuthType = it.toInt() }
                            }
                            if (tuic || hy2 || DataStore.serverAuthType != 0) field(if (tuic || hy2) stringResource(R.string.password) else stringResource(R.string.hysteria_auth_payload),DataStore.serverPassword,true) { DataStore.serverPassword = it }
                        }
                        "Security" -> {
                            if (tuic) toggle(stringResource(R.string.tls_disable_sni),DataStore.serverDisableSNI) { DataStore.serverDisableSNI = it }
                            if (!tuic || !DataStore.serverDisableSNI) field(stringResource(R.string.editor_server_name_sni),DataStore.serverSNI) { DataStore.serverSNI = it }
                            if (!hy2) field("ALPN",DataStore.serverALPN) { DataStore.serverALPN = it }
                            field(stringResource(R.string.editor_ca_certificate_pem),DataStore.serverCertificates) { DataStore.serverCertificates = it }
                            toggle(stringResource(R.string.editor_allow_insecure_connections),DataStore.serverAllowInsecure) { DataStore.serverAllowInsecure = it }
                            val tlsRaw = store.getString("quicTlsOptions","").orEmpty()
                            val tls = runCatching { org.json.JSONObject(tlsRaw.ifBlank { "{}" }) }.getOrNull()
                            if (tls == null) {
                                extra("quicTlsOptions",stringResource(R.string.profile_repair_tls_options_json))
                            } else {
                                listOf("certificate_path" to stringResource(R.string.profile_ca_certificate_path), "client_certificate" to stringResource(R.string.profile_client_certificate_pem), "client_certificate_path" to stringResource(R.string.profile_client_certificate_path), "client_key" to stringResource(R.string.profile_client_private_key_pem), "client_key_path" to stringResource(R.string.profile_client_private_key_path), "handshake_timeout" to stringResource(R.string.editor_handshake_timeout)).forEach { (key,label) ->
                                    field(label,tls.optString(key),key == "client_key") {
                                        if (it.isBlank()) tls.remove(key) else tls.put(key,it)
                                        store.putString("quicTlsOptions",tls.toString())
                                    }
                                }
                                listOf("certificate_public_key_sha256" to stringResource(R.string.profile_sha_256_public_key_pins), "curve_preferences" to stringResource(R.string.editor_curve_preferences)).forEach { (key,label) ->
                                    val array = tls.optJSONArray(key)
                                    val value = if (array != null) (0 until array.length()).joinToString(", ") { array.getString(it) } else tls.optString(key)
                                    field(label,value) {
                                        if (it.isBlank()) tls.remove(key) else tls.put(key,org.json.JSONArray(it.split(",").map { v -> v.trim() }.filter { v -> v.isNotEmpty() }))
                                        store.putString("quicTlsOptions",tls.toString())
                                    }
                                }
                            }
                            Text(stringResource(R.string.profile_quic_tls_hint))
                        }
                        "Transport" -> {
                            if (tuic) {
                                choices(listOf("cubic","new_reno","bbr").map { it to it },DataStore.serverCongestionController) { DataStore.serverCongestionController = it }
                                choices(listOf("native" to stringResource(R.string.profile_native),"quic" to "QUIC"),DataStore.serverUDPRelayMode) { DataStore.serverUDPRelayMode = it; if (it == "quic") store.putBoolean("tuicUdpOverStream",false) }
                                toggle(stringResource(R.string.profile_zero_rtt_handshake),DataStore.serverReduceRTT) { DataStore.serverReduceRTT = it }
                                if (DataStore.serverUDPRelayMode != "quic") flag("tuicUdpOverStream",stringResource(R.string.editor_udp_over_stream))
                                extra("tuicHeartbeat",stringResource(R.string.profile_heartbeat))
                            } else {
                                if (!hy2) choices(listOf("0" to "UDP","1" to "FakeTCP","2" to "WeChat video"),DataStore.serverProtocolInt.toString()) { DataStore.serverProtocolInt = it.toInt() }
                                number(stringResource(R.string.editor_upload_bandwidth_mbps),DataStore.serverUploadSpeed) { DataStore.serverUploadSpeed = it }
                                number(stringResource(R.string.editor_download_bandwidth_mbps),DataStore.serverDownloadSpeed) { DataStore.serverDownloadSpeed = it }
                                if (hy2) choices(listOf("salamander" to "Salamander","gecko" to "Gecko"),store.getString("hy2ObfsType","salamander").orEmpty()) { store.putString("hy2ObfsType",it) }
                                field(stringResource(R.string.profile_obfuscation_password),DataStore.serverObfs,true) { DataStore.serverObfs = it }
                                if (hy2) {
                                    if (store.getString("hy2ObfsType","salamander") == "gecko") {
                                        extra("hy2GeckoMin",stringResource(R.string.profile_gecko_minimum_packet_size))
                                        extra("hy2GeckoMax",stringResource(R.string.profile_gecko_maximum_packet_size))
                                    }
                                    choices(listOf("" to stringResource(R.string.routing_logic_default),"standard" to "Standard","conservative" to stringResource(R.string.profile_conservative),"aggressive" to stringResource(R.string.profile_aggressive)),store.getString("hy2BbrProfile","").orEmpty()) { store.putString("hy2BbrProfile",it) }
                                }
                                number(stringResource(R.string.profile_hop_interval_seconds),DataStore.serverHopInterval) { DataStore.serverHopInterval = it }
                                if (hy2) extra("hy2HopIntervalMax",stringResource(R.string.profile_maximum_hop_interval))
                            }
                        }
                        "Advanced" -> {
                            if (tuic || hy2 || DataStore.serverProtocolInt == 0) VlessDialer(store.getString("outboundDialer","").orEmpty()) { store.putString("outboundDialer",it); revision++ }
                            if (tuic || hy2) {
                                choices(listOf("" to "TCP + UDP","tcp" to "TCP","udp" to "UDP"),store.getString(prefix+"Network","").orEmpty()) { store.putString(prefix+"Network",it) }
                                listOf("IdleTimeout" to stringResource(R.string.profile_idle_timeout),"KeepAlive" to stringResource(R.string.profile_keep_alive_period),"StreamWindow" to stringResource(R.string.profile_stream_receive_window),"ConnectionWindow" to stringResource(R.string.profile_connection_receive_window),"MaxStreams" to stringResource(R.string.profile_maximum_concurrent_streams),"InitialPacket" to stringResource(R.string.profile_initial_packet_size)).forEach { (key,label) -> extra(prefix+key,label) }
                                flag(prefix+"DisablePathMtu",stringResource(R.string.profile_disable_path_mtu_discovery))
                                if (hy2) {
                                    flag("hy2BrutalDebug",stringResource(R.string.profile_brutal_debug))
                                    flag("hy2DisableChrome",stringResource(R.string.profile_disable_chrome_parrot))
                                    extra("hy2Realm","Realm (JSON)")
                                }
                            } else {
                                number(stringResource(R.string.profile_stream_receive_window),DataStore.serverStreamReceiveWindow) { DataStore.serverStreamReceiveWindow = it }
                                number(stringResource(R.string.profile_connection_receive_window),DataStore.serverConnectionReceiveWindow) { DataStore.serverConnectionReceiveWindow = it }
                                toggle(stringResource(R.string.profile_disable_mtu_discovery),DataStore.serverDisableMtuDiscovery) { DataStore.serverDisableMtuDiscovery = it }
                            }
                        }
                    }
                }
            }
        }
    }
}
