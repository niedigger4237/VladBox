package com.niefigger.hub.ui.compose

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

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
    var revision by remember { mutableStateOf(0) }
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
    HubTopAppBar(title = section.ifEmpty { if (isHttp && security == "tls") "HTTPS" else protocol }, onNavigation = onClose, onBack = { if (section.isNotEmpty()) section = "" else onClose() }, extraActions = {
        var expanded by remember { mutableStateOf(false) }
        TextButton(onClick = onSave, enabled = valid) { Text(stringResource(R.string.editor_save)) }
        Box {
            IconButton(onClick = { expanded = true }) { Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_baseline_more_vert_24), "More options") }
            DropdownMenu(expanded, { expanded = false }) { menuItems.forEach { (label, action) -> DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; action() }) } }
        }
    })
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (section.isEmpty()) {
            val sections = listOf("General" to (if (isHttp) "Server and credentials" else if (isTrojan) "Server and password" else if (isVmess) "Server, UUID and encryption" else "Server, UUID and flow"), "Transport" to transport.uppercase(), "Security" to (if (reality) "Reality" else security.ifBlank { "None" }), "Multiplex" to (if (mux) "Enabled" else "Disabled"), "Advanced" to "Network options").filter { !isHttp || it.first in listOf("General","Security","Advanced") }
            items(sections.size) { index ->
                val (name, description) = sections[index]
                Card(onClick = { section = name }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(20.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(name, style = MaterialTheme.typography.titleLarge); Text(description, style = MaterialTheme.typography.bodyMedium) }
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
                } else ProfileText(if (isTrojan) "Password" else "UUID", "uuid", read("uuid"), ::write, secret = isTrojan)
                if (isVless) {
                    Text(stringResource(R.string.editor_flow))
                    ProfileChoices(listOf("" to "None", "xtls-rprx-vision" to "Vision"), read("encryption")) { write("encryption", it) }
                    ProfileText(stringResource(R.string.editor_encryption), "vlessEncryption", read("vlessEncryption"), ::write)
                }
                if (isVmess) {
                    ProfileText("Alter ID", "alterId", read("alterId"), ::write)
                    Text(stringResource(R.string.editor_encryption))
                    ProfileChoices(listOf("auto","none","zero","aes-128-cfb","aes-128-gcm","chacha20-poly1305").map { it to it }, read("encryption")) { write("encryption",it) }
                    ProfileSwitch("Global padding",store.getBoolean("globalPadding",false)) { toggle("globalPadding",it) }
                    ProfileSwitch("Authenticated length",store.getBoolean("authenticatedLength",false)) { toggle("authenticatedLength",it) }
                }
                if (!isTrojan && !isHttp) {
                    Text(stringResource(R.string.editor_packet_encoding))
                    ProfileChoices(listOf("0" to "None","1" to "Packet address","2" to "XUDP"), read("packetEncoding")) { write("packetEncoding",it) }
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
                    ProfileSwitch("Permit without stream",store.getBoolean("grpcPermitWithoutStream",false)) { toggle("grpcPermitWithoutStream",it) }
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
                    listOf("kcpMtu" to "MTU","kcpTti" to "TTI (ms)","kcpUp" to "Uplink capacity","kcpDown" to "Downlink capacity","kcpRead" to "Read buffer size","kcpWrite" to "Write buffer size","kcpHeader" to "Header type","kcpSeed" to "Seed").forEach { (key,label) -> ProfileText(label,key,read(key),::write) }
                    ProfileSwitch("Congestion control", store.getBoolean("kcpCongestion", false)) { toggle("kcpCongestion", it) }
                }
            }
        }
        if (section == "Security") {
            item {
                ProfileSection(stringResource(R.string.editor_security)) {
                    ProfileChoices(listOf("none" to "None", "tls" to "TLS", "reality" to "Reality"), if (reality) "reality" else security) {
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
                            ProfileSwitch("Allow insecure",store.getBoolean("allowInsecure",false)) { toggle("allowInsecure",it) }
                            ProfileSwitch("Disable SNI",store.getBoolean("tlsDisableSni",false)) { toggle("tlsDisableSni",it) }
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
                        ProfileChoices(listOf("auto" to "Automatic", "enabled" to "Enabled", "disabled" to "Disabled"), read("realityHybridMode").ifBlank { "auto" }) { write("realityHybridMode", it) }
                        Text(stringResource(R.string.editor_automatic_follows_the_tls_fingerprint_enabled_requires_a_hybrid_key_share_in_clienthello_disabled_removes_the_hybrid_group), style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_tls_parameters)) {
                        for ((key,label) in listOf("tlsMinVersion" to "Minimum TLS version","tlsMaxVersion" to "Maximum TLS version")) {
                            Text(label)
                            ProfileChoices(listOf("" to "Default","1.0" to "1.0","1.1" to "1.1","1.2" to "1.2","1.3" to "1.3"),read(key)) { write(key,it) }
                        }
                        ProfileText(stringResource(R.string.editor_cipher_suites),"tlsCipherSuites",read("tlsCipherSuites"),::write)
                        ProfileText(stringResource(R.string.editor_curve_preferences),"tlsCurves",read("tlsCurves"),::write)
                        ProfileText(stringResource(R.string.editor_handshake_timeout),"tlsHandshakeTimeout",read("tlsHandshakeTimeout"),::write)
                        Text(stringResource(R.string.editor_tls_engine))
                        ProfileChoices(listOf("" to "Default","go" to "Go"),read("tlsEngine")) { write("tlsEngine",it) }
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_certificates_and_mtls)) {
                        for ((key,label) in listOf("certificates" to "CA certificate (PEM)","tlsCertificatePath" to "CA certificate path","tlsPubKeySha256" to "Public key SHA-256 pin","tlsClientCertificate" to "Client certificate (PEM)","tlsClientCertificatePath" to "Client certificate path","tlsClientKey" to "Client private key (PEM)","tlsClientKeyPath" to "Client private key path")) ProfileText(label,key,read(key),::write)
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_encrypted_client_hello_ech)) {
                        ProfileSwitch("Enable ECH",store.getBoolean("enableECH",false)) { toggle("enableECH",it) }
                        if (store.getBoolean("enableECH",false)) {
                            for ((key,label) in listOf("echConfig" to "ECH configuration","echConfigPath" to "ECH configuration path","echQueryName" to "ECH query server name")) ProfileText(label,key,read(key),::write)
                        }
                    }
                }
                item {
                    ProfileSection(stringResource(R.string.editor_fragmentation_and_advanced_tls)) {
                        ProfileSwitch("TLS fragmentation",store.getBoolean("tlsFragment",false)) { toggle("tlsFragment",it) }
                        if (store.getBoolean("tlsFragment",false)) ProfileText(stringResource(R.string.editor_fragment_fallback_delay),"tlsFragmentFallbackDelay",read("tlsFragmentFallbackDelay"),::write)
                        ProfileSwitch("TLS record fragmentation",store.getBoolean("tlsRecordFragment",false)) { toggle("tlsRecordFragment",it) }
                        if (!reality) {
                            ProfileText(stringResource(R.string.editor_spoof_server_name),"tlsSpoof",read("tlsSpoof"),::write)
                            if (read("tlsSpoof").isNotBlank()) {
                                Text(stringResource(R.string.editor_spoof_method))
                                ProfileChoices(listOf("" to "Default","wrong-sequence" to "Wrong sequence","wrong-checksum" to "Wrong checksum","wrong-ack" to "Wrong ACK","wrong-md5" to "Wrong MD5","wrong-timestamp" to "Wrong timestamp"),read("tlsSpoofMethod")) { write("tlsSpoofMethod",it) }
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
                    ProfileSwitch("Enable multiplex", mux) { toggle("enableMux",it) }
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
                        ProfileSwitch("Enable TCP Brutal",brutal) { toggle("muxBrutal",it) }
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
            item { ProfileSection("Dialer settings") { VlessDialer(read("outboundDialer")) { write("outboundDialer",it) } } }
        }
        if (!tlsValid) item { Text("Check TLS version range, certificate sources and client certificate/key pair.", color = MaterialTheme.colorScheme.error) }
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
    OutlinedTextField(value, { write(key,it) }, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), visualTransformation = if (secret || key == "tlsClientKey") PasswordVisualTransformation() else VisualTransformation.None)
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
            "headers" to "Headers (JSON)",
            "x_padding_bytes" to "Padding bytes",
            "no_grpc_header" to "Disable gRPC header",
            "no_sse_header" to "Disable SSE header",
            "sc_max_buffered_posts" to "Max buffered POSTs",
            "sc_stream_up_server_secs" to "Stream-up server seconds",
            "server_max_header_bytes" to "Server max header bytes",
            "sc_max_each_post_bytes" to "Max POST bytes",
            "sc_min_posts_interval_ms" to "Min POST interval (ms)",
            "x_padding_obfs_mode" to "Padding obfuscation",
            "x_padding_key" to "Padding key",
            "x_padding_header" to "Padding header",
            "x_padding_placement" to "Padding placement",
            "x_padding_method" to "Padding method",
            "uplink_http_method" to "Uplink HTTP method",
            "session_placement" to "Session placement",
            "session_key" to "Session key",
            "session_id_table" to "Session ID table",
            "session_id_length" to "Session ID length",
            "seq_placement" to "Sequence placement",
            "seq_key" to "Sequence key",
            "uplink_data_placement" to "Uplink data placement",
            "uplink_data_key" to "Uplink data key",
            "uplink_chunk_size" to "Uplink chunk size",
            "domain_strategy" to "Domain strategy",
            "congestion_controller" to "Congestion controller",
            "cwnd" to "CWND",
            "xmux" to "XMUX (JSON)",
            "download" to "Download settings (JSON)"
        )

        val xmuxFields = linkedMapOf(
            "xmux.max_concurrency" to "XMUX Max concurrency",
            "xmux.max_connections" to "XMUX Max connections",
            "xmux.c_max_reuse_times" to "XMUX Connection reuse times",
            "xmux.h_max_request_times" to "XMUX HTTP request times",
            "xmux.h_max_reusable_secs" to "XMUX Reusable seconds",
            "xmux.h_keep_alive_period" to "XMUX Keep alive period"
        )
        val downloadFields = linkedMapOf(
            "download.server" to "Download server address",
            "download.server_port" to "Download server port",
            "download.host" to "Download host",
            "download.path" to "Download path",
            "download.x_padding_bytes" to "Download padding bytes",
            "download.headers" to "Download headers (JSON)",
            "download.detour" to "Download detour",
            "download.tls.enabled" to "Download TLS",
            "download.tls.server_name" to "Download SNI",
            "download.tls.insecure" to "Download allow insecure",
            "download.tls.alpn" to "Download ALPN (JSON array)",
            "download.tls.utls.enabled" to "Download uTLS",
            "download.tls.utls.fingerprint" to "Download fingerprint",
            "download.tls.reality.enabled" to "Download Reality",
            "download.tls.reality.public_key" to "Download Reality public key",
            "download.tls.reality.short_id" to "Download Reality short ID",
            "download.tls.reality.mldsa65_verify" to "Download ML-DSA-65 key",
            "download.tls.reality.support_x25519mlkem768" to "Download hybrid key share",
            "download.tls.reality.require_x25519mlkem768" to "Require download hybrid key share"
        )

    val validation = remember(raw, mode, reality) { runCatching { com.niefigger.hub.fmt.v2ray.XhttpExtra.toSingBox(raw, mode.ifBlank { "auto" }, reality) } }
    val json = remember(raw, validation) {
        // A valid imported Xray object is displayed using normalized field names.
        // Keep the raw text untouched until a structured edit is made.
        validation.getOrNull()?.let { org.json.JSONObject(it) }
            ?: runCatching { org.json.JSONObject(raw.ifBlank { "{}" }) }.getOrNull()
    }
    validation.exceptionOrNull()?.let { Text(it.message ?: "Invalid XHTTP settings", color = MaterialTheme.colorScheme.error) }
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
    if (json == null) Text("Invalid XHTTP JSON", color = MaterialTheme.colorScheme.error)
    else {
        val bools = setOf("no_grpc_header","no_sse_header","x_padding_obfs_mode","download.tls.enabled","download.tls.insecure","download.tls.utls.enabled","download.tls.reality.enabled","download.tls.reality.support_x25519mlkem768","download.tls.reality.require_x25519mlkem768")
        val numbers = setOf("sc_max_buffered_posts","server_max_header_bytes","cwnd","xmux.h_keep_alive_period","download.server_port")
        val objects = setOf("headers","download.headers")
        val arrays = setOf("download.tls.alpn","trusted_x_forwarded_for")
        val download = read("download") != null
        for ((title, entries) in listOf("XHTTP settings" to fields.filterKeys { it !in setOf("xmux","download") }, "XMUX" to xmuxFields, "Download settings" to downloadFields)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (title == "Download settings") {
                ProfileSwitch("Separate download connection",download) { update("download",if (it) org.json.JSONObject().put("x_padding_bytes","100-1000") else null) }
                if (mode == "stream-one" && download) Text("Download connection is not supported in stream-one mode.",color = MaterialTheme.colorScheme.error)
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
                    },label = { Text(label) },modifier = Modifier.fillMaxWidth(),isError = error)
                }
            }
        }
    }
    TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Hide Extra JSON" else "Show Extra JSON") }
    if (showRaw || json == null) OutlinedTextField(raw,change,label = { Text("Extra JSON") },modifier = Modifier.fillMaxWidth())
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
            "bind_interface" to "Bind interface",
            "inet4_bind_address" to "IPv4 bind address",
            "inet6_bind_address" to "IPv6 bind address",
            "protect_path" to "Protect path",
            "routing_mark" to "Routing mark",
            "netns" to "Network namespace",
            "connect_timeout" to "Connect timeout",
            "tcp_keep_alive" to "TCP keepalive",
            "tcp_keep_alive_interval" to "TCP keepalive interval",
            "fallback_delay" to "Fallback delay"
        )
        for ((key,label) in fields) {
            ProfileText(label,key,json.opt(key)?.toString().orEmpty()) { _, value -> update(key,value.takeIf { v -> v.isNotBlank() }) }
        }
        for ((key,label) in linkedMapOf(
            "bind_address_no_port" to "Bind address without port",
            "reuse_addr" to "Reuse address",
            "tcp_fast_open" to "TCP Fast Open",
            "tcp_multi_path" to "Multipath TCP",
            "disable_tcp_keep_alive" to "Disable TCP keepalive",
            "udp_fragment" to "UDP fragmentation"
        )) {
            Text(label)
            ProfileChoices(listOf("" to "Default","true" to "Enabled","false" to "Disabled"),json.opt(key)?.toString().orEmpty()) {
                update(key,it.takeIf { v -> v.isNotBlank() }?.toBooleanStrict())
            }
        }
        Text(stringResource(R.string.editor_network_strategy))
        ProfileChoices(listOf("" to "Unset","default" to "Default","fallback" to "Fallback","hybrid" to "Hybrid"),json.optString("network_strategy")) { update("network_strategy",it.takeIf { v -> v.isNotBlank() }) }
        for ((key,label) in listOf("network_type" to "Network types","fallback_network_type" to "Fallback network types")) {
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
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide extra JSON" else "Show extra JSON") }
    if (advanced || json == null) ProfileText(stringResource(R.string.editor_dialer_extra_json),"outboundDialer",raw) { _, value -> change(value) }
}

@Composable
internal fun UtlsFingerprintPicker(label: String, selected: String, change: (String) -> Unit) {
    val options = listOf("" to "Default / unset", "chrome" to "Chrome", "firefox" to "Firefox",
        "edge" to "Edge", "safari" to "Safari", "ios" to "iOS", "android" to "Android",
        "360" to "360 Browser", "qq" to "QQ Browser", "random" to "Random", "randomized" to "Randomized")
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
