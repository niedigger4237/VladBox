package com.niefigger.hub.ui.compose

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringArrayResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.niefigger.hub.fmt.v2ray.isValidRealityMldsa65
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.niefigger.hub.database.DataStore

@Composable
fun VlessProfileScreen(onSave: () -> Unit, onClose: () -> Unit, menuItems: List<Pair<String, () -> Unit>> = emptyList(), protocol: String = "VLESS") {
    val isVless = protocol == "VLESS"
    val isVmess = protocol == "VMess"
    val isTrojan = protocol == "Trojan"
    val isHttp = protocol == "HTTP"
    val store = DataStore.profileCacheStore
    var revision by remember { mutableIntStateOf(0) }
    fun read(key: String) = store.getString(key, "") ?: ""
    val transport = remember(revision, DataStore.profileCacheStore.observableRevision) { read("type").ifBlank { "tcp" } }
    val security = remember(revision, DataStore.profileCacheStore.observableRevision) { read("security").ifBlank { "none" } }
    val mux = remember(revision, DataStore.profileCacheStore.observableRevision) { store.getBoolean("enableMux", false) }
    fun write(key: String, value: String) { store.putString(key, value); revision++ }
    fun toggle(key: String, value: Boolean) { store.putBoolean(key, value); revision++ }
    var section by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var reality by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(read("realityPubKey").isNotBlank()) }
    val muxValid = !mux || (listOf("muxConcurrency","muxMaxConnections","muxMinStreams").all { read(it).toIntOrNull()?.let { n -> n >= 0 } == true } && (!store.getBoolean("muxBrutal",false) || listOf("muxBrutalUp","muxBrutalDown").all { read(it).toIntOrNull()?.let { n -> n > 0 } == true }))
    val dialerValid = runCatching { org.json.JSONObject(read("outboundDialer").ifBlank { "{}" }) }.isSuccess
    val transportValid = if (isHttp) runCatching { org.json.JSONObject(read("httpHeaders").ifBlank { "{}" }) }.isSuccess else when (transport) {
        "ws" -> read("wsMaxEarlyData").toIntOrNull()?.let { it >= 0 } == true
        "grpc" -> listOf("grpcIdleTimeout","grpcPingTimeout").all { read(it).toIntOrNull()?.let { n -> n >= 0 } == true }
        "kcp" -> listOf("kcpMtu","kcpTti","kcpUp","kcpDown","kcpRead","kcpWrite").all { read(it).isBlank() || read(it).toLongOrNull()?.let { n -> n in 1L..4294967295L } == true }
        "xhttp" -> runCatching { com.niefigger.hub.fmt.v2ray.XhttpExtra.toSingBox(read("xhttpExtra"), read("xhttpMode").ifBlank { "auto" }, reality) }.isSuccess
        else -> true
    }
    val tlsValid = security != "tls" || run {
        val versions = listOf("1.0","1.1","1.2","1.3")
        val min = read("tlsMinVersion"); val max = read("tlsMaxVersion")
        (min.isBlank() || min in versions) && (max.isBlank() || max in versions) &&
            (min.isBlank() || max.isBlank() || versions.indexOf(min) <= versions.indexOf(max)) &&
            (read("certificates").isBlank() || read("tlsCertificatePath").isBlank()) &&
            (read("tlsClientCertificate").isBlank() || read("tlsClientCertificatePath").isBlank()) &&
            (read("tlsClientKey").isBlank() || read("tlsClientKeyPath").isBlank()) &&
            ((read("tlsClientCertificate").isNotBlank() || read("tlsClientCertificatePath").isNotBlank()) == (read("tlsClientKey").isNotBlank() || read("tlsClientKeyPath").isNotBlank())) &&
            (!store.getBoolean("enableECH",false) || read("echConfig").isBlank() || read("echConfigPath").isBlank())
    }
    val valid = (!reality || isValidRealityMldsa65(read("realityMldsa65Verify"))) && tlsValid && transportValid && dialerValid && muxValid && read("serverAddress").isNotBlank() && read("serverPort").toIntOrNull()?.let { it in 1..65535 } == true && (isHttp || read("uuid").isNotBlank()) && (!isVmess || read("alterId").toIntOrNull()?.let { it >= 0 } == true) && (!reality || read("realityPubKey").isNotBlank())
    androidx.activity.compose.BackHandler(enabled = section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
    HubTopAppBar(title = profileSectionTitle(section.ifEmpty { if (isHttp && security == "tls") "HTTPS" else protocol }), onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, content = {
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
            val sections = listOf("General" to (if (isHttp) context.getString(R.string.profile_server_and_credentials) else if (isTrojan) context.getString(R.string.profile_server_and_password) else if (isVmess) context.getString(R.string.profile_server_uuid_and_encryption) else context.getString(R.string.profile_server_uuid_and_flow)), "Transport" to transport.uppercase(), "Security" to (if (reality) "Reality" else security.ifBlank { context.getString(R.string.ssh_auth_type_none) }), "Multiplex" to (if (mux) context.getString(R.string.sc_ui_enabled) else context.getString(R.string.sc_ui_disabled)), "Advanced" to context.getString(R.string.profile_network_options)).filter { !isHttp || it.first in listOf("General","Security","Advanced") }
            items(sections.size) { index ->
                val (name, description) = sections[index]
                Card(onClick = { section = name }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(20.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(profileSectionTitle(name), style = MaterialTheme.typography.titleLarge); Text(description, style = MaterialTheme.typography.bodyMedium) }
                        Text("›", style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }
        if (section == "General") item {
            ProfileSection(stringResource(R.string.editor_general)) {
                ProfileText(stringResource(R.string.editor_profile_name), "name", read("name"), ::write)
                ProfileText(stringResource(R.string.editor_server_address), "serverAddress", read("serverAddress"), ::write)
                ProfileText(stringResource(R.string.editor_server_port), "serverPort", read("serverPort"), ::write)
                if (isHttp) {
                    ProfileText(stringResource(R.string.editor_username), "username", read("username"), ::write)
                    ProfileText(stringResource(R.string.editor_password), "password", read("password"), ::write, secret = true)
                    ProfileText(stringResource(R.string.editor_http_path), "httpPath", read("httpPath"), ::write)
                    ProfileText(stringResource(R.string.editor_http_headers_json), "httpHeaders", read("httpHeaders"), ::write)
                } else ProfileText(if (isTrojan) stringResource(R.string.password) else "UUID", "uuid", read("uuid"), ::write, secret = isTrojan)
                if (isVless) {
                    Text(stringResource(R.string.editor_flow))
                    ProfileChoices(listOf("" to stringResource(R.string.ssh_auth_type_none), "xtls-rprx-vision" to "Vision"), read("encryption")) { write("encryption", it) }
                    ProfileText(stringResource(R.string.editor_encryption), "vlessEncryption", read("vlessEncryption"), ::write)
                }
                if (isVmess) {
                    ProfileText("Alter ID", "alterId", read("alterId"), ::write)
                    Text(stringResource(R.string.editor_encryption))
                    ProfileChoices(listOf("auto","none","zero","aes-128-cfb","aes-128-gcm","chacha20-poly1305").map { it to it }, read("encryption")) { write("encryption",it) }
                    ProfileSwitch(stringResource(R.string.global_padding),store.getBoolean("globalPadding",false)) { toggle("globalPadding",it) }
                    ProfileSwitch(stringResource(R.string.authenticated_length),store.getBoolean("authenticatedLength",false)) { toggle("authenticatedLength",it) }
                }
                if (!isTrojan && !isHttp) {
                    Text(stringResource(R.string.editor_packet_encoding))
                    ProfileChoices(listOf("0" to stringResource(R.string.ssh_auth_type_none),"1" to stringResource(R.string.profile_packet_address),"2" to "XUDP"), read("packetEncoding")) { write("packetEncoding",it) }
                }
            }
        }
        if (section == "Transport") item {
            ProfileSection(stringResource(R.string.editor_transport)) {
                ProfileChoices(listOf("tcp" to "TCP", "ws" to "WebSocket", "grpc" to "gRPC", "xhttp" to "XHTTP", "http" to "HTTP", "httpupgrade" to "HTTP Upgrade", "kcp" to "mKCP", "quic" to "QUIC"), transport) { write("type", it) }
                if (transport in listOf("ws","http","httpupgrade","xhttp")) {
                    ProfileText(stringResource(R.string.editor_host), "host", read("host"), ::write)
                    ProfileText(stringResource(R.string.editor_path), "path", read("path"), ::write)
                }
                if (transport == "xhttp") {
                    ProfileChoices(listOf("auto","packet-up","stream-up","stream-one").map { it to it }, read("xhttpMode").ifBlank { "auto" }) { write("xhttpMode", it) }
                    XhttpComposeFields(read("xhttpExtra"), read("xhttpMode"), reality) { write("xhttpExtra", it) }
                }
                if (transport == "grpc") {
                    ProfileText(stringResource(R.string.editor_service_name), "path", read("path"), ::write)
                    ProfileText(stringResource(R.string.editor_idle_timeout_seconds), "grpcIdleTimeout", read("grpcIdleTimeout"), ::write)
                    ProfileText(stringResource(R.string.editor_ping_timeout_seconds), "grpcPingTimeout", read("grpcPingTimeout"), ::write)
                    ProfileSwitch(stringResource(R.string.profile_permit_without_stream),store.getBoolean("grpcPermitWithoutStream",false)) { toggle("grpcPermitWithoutStream",it) }
                }
                if (transport == "ws") {
                    ProfileText(stringResource(R.string.editor_max_early_data), "wsMaxEarlyData", read("wsMaxEarlyData"), ::write)
                    ProfileText(stringResource(R.string.editor_early_data_header), "earlyDataHeaderName", read("earlyDataHeaderName"), ::write)
                }
                if (transport == "http") {
                    ProfileText(stringResource(R.string.editor_http_method), "httpMethod", read("httpMethod"), ::write)
                    ProfileText(stringResource(R.string.editor_idle_timeout_e_g_30s), "httpIdleTimeout", read("httpIdleTimeout"), ::write)
                    ProfileText(stringResource(R.string.editor_ping_timeout_e_g_15s), "httpPingTimeout", read("httpPingTimeout"), ::write)
                }
                if (transport in listOf("http","ws","httpupgrade")) ProfileText(stringResource(R.string.editor_headers), "transportHeaders", read("transportHeaders"), ::write)
                if (transport == "kcp") {
                    listOf("kcpMtu" to "MTU","kcpTti" to "TTI (ms)","kcpUp" to stringResource(R.string.profile_uplink_capacity),"kcpDown" to stringResource(R.string.profile_downlink_capacity),"kcpRead" to stringResource(R.string.profile_read_buffer_size),"kcpWrite" to stringResource(R.string.profile_write_buffer_size),"kcpHeader" to stringResource(R.string.profile_header_type),"kcpSeed" to stringResource(R.string.profile_seed)).forEach { (key,label) -> ProfileText(label,key,read(key),::write) }
                    ProfileSwitch(stringResource(R.string.profile_congestion_control), store.getBoolean("kcpCongestion", false)) { toggle("kcpCongestion", it) }
                }
            }
        }
        if (section == "Security") {
            item {
                ProfileSection(stringResource(R.string.editor_security)) {
                    ProfileChoices(listOf("none" to stringResource(R.string.ssh_auth_type_none), "tls" to "TLS", "reality" to "Reality"), if (reality) "reality" else security) {
                        reality = it == "reality"
                        write("security", if (reality) "tls" else it)
                        if (!reality) { write("realityPubKey",""); write("realityShortId",""); write("realityMldsa65Verify",""); write("realityHybridMode","auto") }
                        else { toggle("tlsDisableSni",false); write("tlsSpoof",""); write("tlsSpoofMethod","") }
                    }
                    if ("tls" in security) {
                        ProfileText(stringResource(R.string.editor_server_name_sni), "sni", read("sni"), ::write)
                        ProfileText("ALPN", "alpn", read("alpn"), ::write)
                        UtlsFingerprintPicker("uTLS fingerprint", read("utlsFingerprint")) { write("utlsFingerprint", it) }
                        if (!reality) {
                            ProfileSwitch(stringResource(R.string.editor_allow_insecure_connections),store.getBoolean("allowInsecure",false)) { toggle("allowInsecure",it) }
                            ProfileSwitch(stringResource(R.string.tls_disable_sni),store.getBoolean("tlsDisableSni",false)) { toggle("tlsDisableSni",it) }
                        }
                    }
                }
            }
            if ("tls" in security) {
                if (reality) item {
                    ProfileSection("Reality") {
                        ProfileText(stringResource(R.string.editor_public_key),"realityPubKey",read("realityPubKey"),::write)
                        ProfileText(stringResource(R.string.editor_short_id),"realityShortId",read("realityShortId"),::write)
                        ProfileText(stringResource(R.string.editor_ml_dsa_65_verification_key_optional), "realityMldsa65Verify", read("realityMldsa65Verify"), ::write)
                        if (!isValidRealityMldsa65(read("realityMldsa65Verify"))) Text(stringResource(R.string.editor_invalid_ml_dsa_65_public_key), color = MaterialTheme.colorScheme.error)
                        Text("X25519MLKEM768")
                        val hybridOptions = stringArrayResource(R.array.reality_hybrid_values)
                            .zip(stringArrayResource(R.array.reality_hybrid_entries))
                        ProfileChoices(hybridOptions, read("realityHybridMode").ifBlank { "auto" }) {
                            write("realityHybridMode", it)
                        }
                        Text(stringResource(R.string.editor_automatic_follows_the_tls_fingerprint_enabled_requires_a_hybrid_key_share_in_clienthello_disabled_removes_the_hybrid_group), style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_tls_parameters)) {
                        for ((key,label) in listOf("tlsMinVersion" to stringResource(R.string.profile_minimum_tls_version),"tlsMaxVersion" to stringResource(R.string.profile_maximum_tls_version))) {
                            Text(label)
                            ProfileChoices(listOf("" to stringResource(R.string.routing_logic_default),"1.0" to "1.0","1.1" to "1.1","1.2" to "1.2","1.3" to "1.3"),read(key)) { write(key,it) }
                        }
                        ProfileText(stringResource(R.string.editor_cipher_suites),"tlsCipherSuites",read("tlsCipherSuites"),::write)
                        ProfileText(stringResource(R.string.editor_curve_preferences),"tlsCurves",read("tlsCurves"),::write)
                        ProfileText(stringResource(R.string.editor_handshake_timeout),"tlsHandshakeTimeout",read("tlsHandshakeTimeout"),::write)
                        Text(stringResource(R.string.editor_tls_engine))
                        ProfileChoices(listOf("" to stringResource(R.string.routing_logic_default),"go" to "Go"),read("tlsEngine")) { write("tlsEngine",it) }
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_certificates_and_mtls)) {
                        for ((key,label) in listOf("certificates" to stringResource(R.string.editor_ca_certificate_pem),"tlsCertificatePath" to stringResource(R.string.profile_ca_certificate_path),"tlsPubKeySha256" to stringResource(R.string.profile_public_key_sha_256_pin),"tlsClientCertificate" to stringResource(R.string.profile_client_certificate_pem),"tlsClientCertificatePath" to stringResource(R.string.profile_client_certificate_path),"tlsClientKey" to stringResource(R.string.profile_client_private_key_pem),"tlsClientKeyPath" to stringResource(R.string.profile_client_private_key_path))) ProfileText(label,key,read(key),::write)
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_encrypted_client_hello_ech)) {
                        ProfileSwitch(stringResource(R.string.editor_enable_ech),store.getBoolean("enableECH",false)) { toggle("enableECH",it) }
                        if (store.getBoolean("enableECH",false)) {
                            for ((key,label) in listOf("echConfig" to stringResource(R.string.profile_ech_configuration),"echConfigPath" to stringResource(R.string.profile_ech_configuration_path),"echQueryName" to stringResource(R.string.profile_ech_query_server_name))) ProfileText(label,key,read(key),::write)
                        }
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_fragmentation_and_advanced_tls)) {
                        ProfileSwitch(stringResource(R.string.profile_tls_fragmentation),store.getBoolean("tlsFragment",false)) { toggle("tlsFragment",it) }
                        if (store.getBoolean("tlsFragment",false)) ProfileText(stringResource(R.string.editor_fragment_fallback_delay),"tlsFragmentFallbackDelay",read("tlsFragmentFallbackDelay"),::write)
                        ProfileSwitch(stringResource(R.string.profile_tls_record_fragmentation),store.getBoolean("tlsRecordFragment",false)) { toggle("tlsRecordFragment",it) }
                        if (!reality) {
                            ProfileText(stringResource(R.string.editor_spoof_server_name),"tlsSpoof",read("tlsSpoof"),::write)
                            if (read("tlsSpoof").isNotBlank()) {
                                Text(stringResource(R.string.editor_spoof_method))
                                ProfileChoices(listOf("" to stringResource(R.string.routing_logic_default),"wrong-sequence" to stringResource(R.string.profile_wrong_sequence),"wrong-checksum" to stringResource(R.string.profile_wrong_checksum),"wrong-ack" to stringResource(R.string.profile_wrong_ack),"wrong-md5" to stringResource(R.string.profile_wrong_md5),"wrong-timestamp" to stringResource(R.string.profile_wrong_timestamp)),read("tlsSpoofMethod")) { write("tlsSpoofMethod",it) }
                            }
                        }
                        ProfileSwitch("Kernel TLS TX",store.getBoolean("tlsKernelTx",false)) { toggle("tlsKernelTx",it) }
                        ProfileSwitch("Kernel TLS RX",store.getBoolean("tlsKernelRx",false)) { toggle("tlsKernelRx",it) }
                    }
                }
            }
        }
        if (section == "Multiplex") {
            item {
                ProfileSection(stringResource(R.string.editor_multiplex)) {
                    ProfileSwitch(stringResource(R.string.editor_enable_multiplex), mux) { toggle("enableMux",it) }
                    if (mux) {
                        Text(stringResource(R.string.editor_protocol))
                        ProfileChoices(listOf("0" to "h2mux","1" to "smux","2" to "yamux","3" to "rmux (experimental)"), read("muxType")) { write("muxType",it) }
                        ProfileSwitch("Padding",store.getBoolean("muxPadding",false)) { toggle("muxPadding",it) }
                    }
                }
            }
            if (mux) {
                item {
                    ProfileSection(stringResource(R.string.editor_connection_limits)) {
                        if (!muxValid) Text(stringResource(R.string.editor_check_connection_limits_and_brutal_bandwidth),color = MaterialTheme.colorScheme.error)
                        val connectionMode = (read("muxMaxConnections").toIntOrNull() ?: 0) > 0 || (read("muxMinStreams").toIntOrNull() ?: 0) > 0
                        Text(stringResource(R.string.editor_maximum_streams_and_connection_limits_are_alternative_settings),style = MaterialTheme.typography.bodySmall)
                        if (!connectionMode) ProfileText(stringResource(R.string.editor_maximum_streams),"muxConcurrency",read("muxConcurrency"),::write)
                        ProfileText(stringResource(R.string.editor_maximum_connections),"muxMaxConnections",read("muxMaxConnections")) { key,value ->
                            write(key,value)
                            if ((value.toIntOrNull() ?: 0) > 0) write("muxConcurrency","0")
                        }
                        ProfileText(stringResource(R.string.editor_minimum_streams),"muxMinStreams",read("muxMinStreams")) { key,value ->
                            write(key,value)
                            if ((value.toIntOrNull() ?: 0) > 0) write("muxConcurrency","0")
                        }
                    }
                }
                item {
                    ProfileSection("TCP Brutal") {
                        val brutal = store.getBoolean("muxBrutal",false)
                        ProfileSwitch(stringResource(R.string.profile_enable_tcp_brutal),brutal) { toggle("muxBrutal",it) }
                        if (brutal) {
                            ProfileText(stringResource(R.string.editor_upload_bandwidth_mbps),"muxBrutalUp",read("muxBrutalUp"),::write)
                            ProfileText(stringResource(R.string.editor_download_bandwidth_mbps),"muxBrutalDown",read("muxBrutalDown"),::write)
                        }
                    }
                }
            }
        }
        if (section == "Advanced") {
            if (!isHttp) item { ProfileSection(stringResource(R.string.editor_network)) { ProfileChoices(listOf("" to "TCP + UDP","tcp" to "TCP","udp" to "UDP"), read("vlessNetwork")) { write("vlessNetwork",it) } } }
            item { ProfileSection(stringResource(R.string.profile_dialer_settings)) { VlessDialer(read("outboundDialer")) { write("outboundDialer",it) } } }
        }
        if (!tlsValid) item { Text(stringResource(R.string.profile_v2ray_invalid_tls), color = MaterialTheme.colorScheme.error) }
        if (section.isEmpty()) item { Button(onClick = onSave, modifier = Modifier.fillMaxWidth(), enabled = valid) { Text(stringResource(R.string.editor_save_profile)) } }
    }
    }
}

@Composable private fun ProfileSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}
@Composable private fun ProfileText(label: String, key: String, value: String, write: (String,String)->Unit) = ProfileText(label,key,value,write,false)
@Composable private fun ProfileText(label: String, key: String, value: String, write: (String,String)->Unit, secret: Boolean) {
    OutlinedTextField(value, { write(key,it) }, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), maxLines = 6, visualTransformation = if (secret || key == "tlsClientKey") PasswordVisualTransformation() else VisualTransformation.None)
}
@Composable private fun ProfileSwitch(label: String, value: Boolean, change: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, change)
    }
}
@Composable internal fun ProfileChoices(options: List<Pair<String,String>>, selected: String, change: (String)->Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (value,label) ->
                    if (selected == value) Button(onClick = { change(value) }, modifier = Modifier.weight(1f)) { Text(label) }
                    else OutlinedButton(onClick = { change(value) }, modifier = Modifier.weight(1f)) { Text(label) }
                }
            }
        }
    }
}

@Composable private fun XhttpComposeFields(raw: String, mode: String, reality: Boolean, change: (String) -> Unit) {
        val fields = linkedMapOf(
            "headers" to stringResource(R.string.xhttp_field_headers),
            "x_padding_bytes" to stringResource(R.string.xhttp_field_x_padding_bytes),
            "no_grpc_header" to stringResource(R.string.xhttp_field_no_grpc_header),
            "no_sse_header" to stringResource(R.string.xhttp_field_no_sse_header),
            "sc_max_buffered_posts" to stringResource(R.string.xhttp_field_sc_max_buffered_posts),
            "sc_stream_up_server_secs" to stringResource(R.string.xhttp_field_sc_stream_up_server_secs),
            "server_max_header_bytes" to stringResource(R.string.xhttp_field_server_max_header_bytes),
            "sc_max_each_post_bytes" to stringResource(R.string.xhttp_field_sc_max_each_post_bytes),
            "sc_min_posts_interval_ms" to stringResource(R.string.xhttp_field_sc_min_posts_interval_ms),
            "x_padding_obfs_mode" to stringResource(R.string.xhttp_field_x_padding_obfs_mode),
            "x_padding_key" to stringResource(R.string.xhttp_field_x_padding_key),
            "x_padding_header" to stringResource(R.string.xhttp_field_x_padding_header),
            "x_padding_placement" to stringResource(R.string.xhttp_field_x_padding_placement),
            "x_padding_method" to stringResource(R.string.xhttp_field_x_padding_method),
            "uplink_http_method" to stringResource(R.string.xhttp_field_uplink_http_method),
            "session_placement" to stringResource(R.string.xhttp_field_session_placement),
            "session_key" to stringResource(R.string.xhttp_field_session_key),
            "session_id_table" to stringResource(R.string.xhttp_field_session_id_table),
            "session_id_length" to stringResource(R.string.xhttp_field_session_id_length),
            "seq_placement" to stringResource(R.string.xhttp_field_seq_placement),
            "seq_key" to stringResource(R.string.xhttp_field_seq_key),
            "uplink_data_placement" to stringResource(R.string.xhttp_field_uplink_data_placement),
            "uplink_data_key" to stringResource(R.string.xhttp_field_uplink_data_key),
            "uplink_chunk_size" to stringResource(R.string.xhttp_field_uplink_chunk_size),
            "domain_strategy" to stringResource(R.string.xhttp_field_domain_strategy),
            "congestion_controller" to stringResource(R.string.xhttp_field_congestion_controller),
            "cwnd" to stringResource(R.string.xhttp_field_cwnd),
            "xmux" to stringResource(R.string.xhttp_field_xmux),
            "download" to stringResource(R.string.xhttp_field_download)
        )

        val xmuxFields = linkedMapOf(
            "xmux.max_concurrency" to stringResource(R.string.xhttp_field_xmux_max_concurrency),
            "xmux.max_connections" to stringResource(R.string.xhttp_field_xmux_max_connections),
            "xmux.c_max_reuse_times" to stringResource(R.string.xhttp_field_xmux_c_max_reuse_times),
            "xmux.h_max_request_times" to stringResource(R.string.xhttp_field_xmux_h_max_request_times),
            "xmux.h_max_reusable_secs" to stringResource(R.string.xhttp_field_xmux_h_max_reusable_secs),
            "xmux.h_keep_alive_period" to stringResource(R.string.xhttp_field_xmux_h_keep_alive_period)
        )
        val downloadFields = linkedMapOf(
            "download.server" to stringResource(R.string.xhttp_field_download_server),
            "download.server_port" to stringResource(R.string.xhttp_field_download_server_port),
            "download.host" to stringResource(R.string.xhttp_field_download_host),
            "download.path" to stringResource(R.string.xhttp_field_download_path),
            "download.x_padding_bytes" to stringResource(R.string.xhttp_field_download_x_padding_bytes),
            "download.headers" to stringResource(R.string.xhttp_field_download_headers),
            "download.detour" to stringResource(R.string.xhttp_field_download_detour),
            "download.tls.enabled" to stringResource(R.string.xhttp_field_download_tls_enabled),
            "download.tls.server_name" to stringResource(R.string.xhttp_field_download_tls_server_name),
            "download.tls.insecure" to stringResource(R.string.xhttp_field_download_tls_insecure),
            "download.tls.alpn" to stringResource(R.string.xhttp_field_download_tls_alpn),
            "download.tls.utls.enabled" to stringResource(R.string.xhttp_field_download_tls_utls_enabled),
            "download.tls.utls.fingerprint" to stringResource(R.string.xhttp_field_download_tls_utls_fingerprint),
            "download.tls.reality.enabled" to stringResource(R.string.xhttp_field_download_tls_reality_enabled),
            "download.tls.reality.public_key" to stringResource(R.string.xhttp_field_download_tls_reality_public_key),
            "download.tls.reality.short_id" to stringResource(R.string.xhttp_field_download_tls_reality_short_id),
            "download.tls.reality.mldsa65_verify" to stringResource(R.string.xhttp_field_download_tls_reality_mldsa65_verify),
            "download.tls.reality.support_x25519mlkem768" to stringResource(R.string.xhttp_field_download_tls_reality_support_x25519mlkem768),
            "download.tls.reality.require_x25519mlkem768" to stringResource(R.string.xhttp_field_download_tls_reality_require_x25519mlkem768)
        )

    val validation = remember(raw, mode, reality) { runCatching { com.niefigger.hub.fmt.v2ray.XhttpExtra.toSingBox(raw, mode.ifBlank { "auto" }, reality) } }
    val json = remember(raw, validation) {
        // A valid imported Xray object is displayed using normalized field names.
        // Keep the raw text untouched until a structured edit is made.
        validation.getOrNull()?.let { org.json.JSONObject(it) }
            ?: runCatching { org.json.JSONObject(raw.ifBlank { "{}" }) }.getOrNull()
    }
    if (validation.isFailure) Text(stringResource(R.string.xhttp_invalid_settings), color = MaterialTheme.colorScheme.error)
    var showRaw by remember { mutableStateOf(false) }
    fun read(key: String): Any? {
        val parts = key.split('.')
        val parent = parts.dropLast(1).fold(json) { obj, part -> obj?.optJSONObject(part) }
        return parent?.opt(parts.last())?.takeUnless { it == org.json.JSONObject.NULL }
    }
    fun update(key: String, value: Any?) {
        if (json == null) return
        val copy = org.json.JSONObject(json.toString())
        val parts = key.split('.')
        val target = parts.dropLast(1).fold(copy) { obj, part -> obj.optJSONObject(part) ?: org.json.JSONObject().also { obj.put(part,it) } }
        if (value == null) target.remove(parts.last()) else target.put(parts.last(),value)
        change(copy.toString())
    }
    if (json == null) Text(stringResource(R.string.xhttp_invalid_json), color = MaterialTheme.colorScheme.error)
    else {
        val bools = setOf("no_grpc_header","no_sse_header","x_padding_obfs_mode","download.tls.enabled","download.tls.insecure","download.tls.utls.enabled","download.tls.reality.enabled","download.tls.reality.support_x25519mlkem768","download.tls.reality.require_x25519mlkem768")
        val numbers = setOf("sc_max_buffered_posts","server_max_header_bytes","cwnd","xmux.h_keep_alive_period","download.server_port")
        val objects = setOf("headers","download.headers")
        val arrays = setOf("download.tls.alpn","trusted_x_forwarded_for")
        val download = read("download") != null
        val groups = listOf(
            R.string.xhttp_advanced_settings to fields.filterKeys { it !in setOf("xmux", "download") },
            R.string.xhttp_xmux_group to xmuxFields,
            R.string.xhttp_download_group to downloadFields,
        )
        for ((title, entries) in groups) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (title == R.string.xhttp_download_group) {
                ProfileSwitch(stringResource(R.string.xhttp_separate_download),download) { update("download",if (it) org.json.JSONObject().put("x_padding_bytes","100-1000") else null) }
                if (mode == "stream-one" && download) Text(stringResource(R.string.xhttp_stream_one_download_warning),color = MaterialTheme.colorScheme.error)
                if (!download) continue
            }
            for ((key,label) in entries) {
                if (key == "download.tls.utls.fingerprint") UtlsFingerprintPicker(label, read(key)?.toString().orEmpty()) { update(key, it.ifBlank { null }) }
                else if (key in bools) ProfileSwitch(label,read(key) == true) { update(key,it) }
                else {
                    var draft by remember(key,read(key)?.toString()) { mutableStateOf(read(key)?.toString().orEmpty()) }
                    var error by remember(key) { mutableStateOf(false) }
                    OutlinedTextField(draft,{ value ->
                        draft = value
                        runCatching {
                            val v = value.trim()
                            val parsed = if (v.isEmpty()) null else when (key) {
                                in numbers -> v.toLong().also { require(it >= if (key == "xmux.h_keep_alive_period") -1 else 0); if (key == "download.server_port") require(it in 1L..65535L) }
                                in objects -> org.json.JSONObject(v)
                                in arrays -> org.json.JSONArray(v)
                                else -> v
                            }
                            update(key,parsed)
                        }.onSuccess { error = false }.onFailure { error = true }
                    },label = { Text(label) },modifier = Modifier.fillMaxWidth(),maxLines = 6,isError = error)
                }
            }
        }
    }
    TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) stringResource(R.string.profile_hide_extra_json) else stringResource(R.string.profile_show_extra_json)) }
    if (showRaw || json == null) OutlinedTextField(raw,change,label = { Text(stringResource(R.string.profile_extra_json)) },modifier = Modifier.fillMaxWidth(), maxLines = 10)
}

@Composable internal fun VlessDialer(raw: String, change: (String)->Unit) {
    var advanced by remember { mutableStateOf(false) }
    val json = remember(raw) { runCatching { org.json.JSONObject(raw.ifBlank { "{}" }) }.getOrNull() }
    fun update(key: String, value: Any?) {
        if (json == null) return
        val copy = org.json.JSONObject(json.toString())
        if (value == null) copy.remove(key) else copy.put(key,value)
        change(copy.toString())
    }
    if (json == null) {
        Text(stringResource(R.string.editor_invalid_dialer_json_correct_the_json_below),color = MaterialTheme.colorScheme.error)
    } else {
        val fields = linkedMapOf(
            "bind_interface" to stringResource(R.string.profile_bind_interface),
            "inet4_bind_address" to stringResource(R.string.profile_ipv4_bind_address),
            "inet6_bind_address" to stringResource(R.string.profile_ipv6_bind_address),
            "protect_path" to stringResource(R.string.profile_protect_path),
            "routing_mark" to stringResource(R.string.profile_routing_mark),
            "netns" to stringResource(R.string.profile_network_namespace),
            "connect_timeout" to stringResource(R.string.profile_connect_timeout),
            "tcp_keep_alive" to stringResource(R.string.profile_tcp_keepalive),
            "tcp_keep_alive_interval" to stringResource(R.string.profile_tcp_keepalive_interval),
            "fallback_delay" to stringResource(R.string.profile_fallback_delay)
        )
        for ((key,label) in fields) {
            ProfileText(label,key,json.opt(key)?.toString().orEmpty()) { _, value -> update(key,value.takeIf { v -> v.isNotBlank() }) }
        }
        for ((key,label) in linkedMapOf(
            "bind_address_no_port" to stringResource(R.string.profile_bind_address_without_port),
            "reuse_addr" to stringResource(R.string.profile_reuse_address),
            "tcp_fast_open" to "TCP Fast Open",
            "tcp_multi_path" to "Multipath TCP",
            "disable_tcp_keep_alive" to stringResource(R.string.profile_disable_tcp_keepalive),
            "udp_fragment" to stringResource(R.string.profile_udp_fragmentation)
        )) {
            Text(label)
            ProfileChoices(listOf("" to stringResource(R.string.routing_logic_default),"true" to stringResource(R.string.sc_ui_enabled),"false" to stringResource(R.string.sc_ui_disabled)),json.opt(key)?.toString().orEmpty()) {
                update(key,it.takeIf { v -> v.isNotBlank() }?.toBooleanStrict())
            }
        }
        Text(stringResource(R.string.editor_network_strategy))
        ProfileChoices(listOf("" to stringResource(R.string.profile_unset),"default" to stringResource(R.string.routing_logic_default),"fallback" to stringResource(R.string.profile_fallback),"hybrid" to stringResource(R.string.profile_hybrid)),json.optString("network_strategy")) { update("network_strategy",it.takeIf { v -> v.isNotBlank() }) }
        for ((key,label) in listOf("network_type" to stringResource(R.string.profile_network_types),"fallback_network_type" to stringResource(R.string.profile_fallback_network_types))) {
            val values = json.optJSONArray(key)
            val selected = if (values != null) (0 until values.length()).map { values.optString(it) }.toSet() else setOf(json.optString(key)).filter { it.isNotBlank() }.toSet()
            Text(label,style = MaterialTheme.typography.titleSmall)
            for (type in listOf("wifi","cellular","ethernet","other")) {
                ProfileSwitch(type,type in selected) { enabled ->
                    val next = if (enabled) selected + type else selected - type
                    update(key,if (next.isEmpty()) null else org.json.JSONArray(next.toList()))
                }
            }
        }
    }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) stringResource(R.string.profile_hide_extra_json) else stringResource(R.string.profile_show_extra_json)) }
    if (advanced || json == null) ProfileText(stringResource(R.string.editor_dialer_extra_json),"outboundDialer",raw) { _, value -> change(value) }
}

@Composable
internal fun UtlsFingerprintPicker(label: String, selected: String, change: (String) -> Unit) {
    val options = listOf("" to stringResource(R.string.profile_default_unset), "chrome" to "Chrome", "firefox" to "Firefox",
        "edge" to "Edge", "safari" to "Safari", "ios" to "iOS", "android" to "Android",
        "360" to "360 Browser", "qq" to "QQ Browser", "random" to stringResource(R.string.random), "randomized" to stringResource(R.string.profile_randomized))
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(options.firstOrNull { it.first == selected }?.second ?: selected, Modifier.weight(1f))
                Text("▾")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, title) ->
                    DropdownMenuItem(text = { Text(if (value == selected) "✓  $title" else title) },
                        onClick = { expanded = false; change(value) })
                }
            }
        }
    }
}
