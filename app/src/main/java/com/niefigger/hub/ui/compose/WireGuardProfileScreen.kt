package com.niefigger.hub.ui.compose

import com.niefigger.hub.fmt.wireguard.AwgValidation
import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.niefigger.hub.ui.profile.WireGuardEditorBindings
import com.niefigger.hub.fmt.wireguard.automaticWireGuardMtu
import com.niefigger.hub.fmt.wireguard.wireGuardReservedError
import com.niefigger.hub.fmt.wireguard.wireGuardTransportError

@Composable
internal fun WireGuardProfileScreen(
    bindings: WireGuardEditorBindings,
    onImport: () -> Unit, onExport: () -> Unit, onSave: () -> Unit, onClose: () -> Unit,
    menuItems: List<Pair<String, () -> Unit>> = emptyList(),
) {
    fun read(key: String): String = bindings.read(key)
    fun write(key: String, value: String) = bindings.write(key, value)
    fun checked(key: String): Boolean = bindings.checked(key)
    fun toggle(key: String, value: Boolean) = bindings.toggle(key, value)
    val awg = checked("awgEnabled")
    val transport = read("wgTransport")
    val transportError = wireGuardTransportError(transport, awg, read("serverAddress"),
        read("serverPort").toIntOrNull() ?: 0, read("wgListenPort").toIntOrNull() ?: -1,
        read("reserved"), read("wgExtraPeers"), read("wgStealthServerName"), checked("wgStealthRecordFragment"),
        read("wgStealthPadding").toIntOrNull() ?: -1, checked("wgStealthFragment"),
        read("wgStealthFingerprint"), read("wgStealthTimeout").toIntOrNull() ?: -1, read("wgTcpByeDpiStrategy"))
    val autoMtu = read("mtu").toIntOrNull() == 0
    val s4 = read("awgS4").toIntOrNull() ?: 0
    val estimatedMtu = automaticWireGuardMtu(awg, s4)
    val reservedError = if (awg) null else wireGuardReservedError(read("reserved"), read("wgExtraPeers"))
    val awgNumbers = listOf("awgJc","awgJmin","awgJmax","awgS1","awgS2","awgS3","awgS4")
    val awgTexts = (1..4).map { "awgH$it" } + (1..5).map { "awgI$it" } + listOf("awgIp","awgId","awgIb","awgHpk","awgCpa","awgRekeyAfter","awgRekeyTimeout","awgRejectAfter","awgKeepaliveTimeout","awgMaxHandshake")
    fun validKey(key: String, optional: Boolean = false): Boolean {
        val value = read(key).trim()
        return (optional && value.isEmpty()) || runCatching { android.util.Base64.decode(value,android.util.Base64.DEFAULT).size == 32 }.getOrDefault(false)
    }
    val awgError = if (awg && awgNumbers.all { read(it).toIntOrNull() != null }) {
        AwgValidation.issue(
            listOf("awgJc", "awgJmin", "awgJmax").map { read(it).toInt() },
            (1..4).map { read("awgS$it").toInt() },
            (1..4).map { read("awgH$it") },
            linkedMapOf("Content padding addition" to read("awgCpa"), "Rekey after time" to read("awgRekeyAfter"),
                "Rekey timeout" to read("awgRekeyTimeout"), "Reject after time" to read("awgRejectAfter"),
                "Keepalive timeout" to read("awgKeepaliveTimeout"), "Max handshake attempts" to read("awgMaxHandshake")),
            read("awgHpk"), (1..5).map { read("awgI$it") }
        )
    } else null
    val nativeAwgError = if (awg) AwgValidation.nativeI1Error(read("awgIp"), read("awgId"), read("awgIb"), read("awgI1")) else null
    val error = when {
        transportError != null -> stringResource(if (transport == "proton_stealth") R.string.wg_proton_stealth_invalid else R.string.wg_proton_tcp_invalid)
        reservedError != null -> stringResource(when (reservedError) {
            "Invalid additional peers JSON." -> R.string.editor_invalid_additional_peers_json
            "Reserved requires a single WireGuard peer." -> R.string.wg_reserved_single_peer
            else -> R.string.wg_reserved_invalid
        })
        !validKey("privateKey") -> stringResource(R.string.profile_private_key_must_contain_32_bytes_in_base64)
        !validKey("peerPublicKey") -> stringResource(R.string.profile_public_key_must_contain_32_bytes_in_base64)
        !validKey("peerPreSharedKey",true) -> stringResource(R.string.profile_invalid_pre_shared_key)
        read("localAddress").isBlank() -> stringResource(R.string.profile_local_address_is_required)
        read("serverAddress").isBlank() -> stringResource(R.string.profile_endpoint_address_is_required)
        read("serverPort").toIntOrNull()?.let { it in 1..65535 } != true -> stringResource(R.string.profile_invalid_endpoint_port)
        read("mtu").toIntOrNull()?.let { it in 0..65535 } != true -> stringResource(R.string.profile_invalid_mtu)
        read("workers").toIntOrNull()?.let { it >= 0 } != true -> stringResource(R.string.profile_invalid_workers_value)
        read("persistentKeepalive").toIntOrNull()?.let { it in 0..65535 } != true -> stringResource(R.string.profile_invalid_keepalive)
        !awg && runCatching { org.json.JSONObject(read("wgDialer").ifBlank { "{}" }) }.isFailure -> stringResource(R.string.profile_invalid_dialer_json)
        read("wgAllowedIps").isBlank() -> stringResource(R.string.profile_allowed_ips_are_required)
        read("wgListenPort").toIntOrNull()?.let { it in 0..65535 } != true -> stringResource(R.string.profile_invalid_listen_port)
        awg && awgNumbers.any { read(it).toIntOrNull()?.let { n -> n >= 0 } != true } -> stringResource(R.string.profile_invalid_amneziawg_numeric_parameter)
        nativeAwgError != null -> stringResource(R.string.awg_native_invalid)
        awgError != null -> awgIssueMessage(awgError)
        awg && awgNumbers.none { (read(it).toIntOrNull() ?: 0) > 0 } && awgTexts.none { read(it).isNotBlank() } && !checked("awgRandomTrailers") && !checked("awgDisableCookies") -> stringResource(R.string.profile_configure_amneziawg_parameters_before_saving)
        else -> null
    }
    val natModes = listOf("" to stringResource(R.string.routing_logic_default), "endpoint_independent" to stringResource(R.string.profile_endpoint_independent), "address_dependent" to stringResource(R.string.profile_address_dependent), "address_and_port_dependent" to stringResource(R.string.profile_address_and_port_dependent))
    var section by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    androidx.activity.compose.BackHandler(enabled = section.isNotEmpty()) { section = "" }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(
            title = profileSectionTitle(section.ifEmpty { if (awg) "AmneziaWG" else "WireGuard" }),
            onNavigation = onClose,
            onBack = { if (section.isNotEmpty()) section = "" else onClose() },
            content = {
                var expanded by remember { mutableStateOf(false) }
                TextButton(onClick = onSave, enabled = error == null) { Text(stringResource(R.string.editor_save)) }
                Box {
                    IconButton(onClick = { expanded = true }) {
                        Icon(androidx.compose.ui.res.painterResource(com.niefigger.hub.R.drawable.ic_baseline_more_vert_24), stringResource(R.string.ui_more_options))
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        menuItems.forEach { (label, action) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; action() })
                        }
                    }
                }
            }
        )
    val context = androidx.compose.ui.platform.LocalContext.current
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (section.isEmpty()) {
            val names = listOf("General","Interface","Peers") + (if (awg) listOf("AWG 1.0","AWG 2.0","AWG 3.1") else emptyList()) + listOf("Advanced")
            val descriptions = mapOf("General" to context.getString(R.string.profile_profile_name_and_protocol),"Interface" to context.getString(R.string.profile_address_keys_and_mtu),"Peers" to context.getString(R.string.profile_endpoints_and_keys),"AWG 1.0" to context.getString(R.string.profile_junk_packets_padding_and_headers),"AWG 2.0" to context.getString(R.string.profile_signature_packets_i1_i5),"AWG 3.1" to context.getString(R.string.profile_protection_and_timers),"Advanced" to context.getString(R.string.profile_network_options_and_configuration_files))
            items(names.size) { index ->
                Card(onClick = { section = names[index] }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(profileSectionTitle(names[index]), style = MaterialTheme.typography.titleLarge)
                            Text(descriptions[names[index]].orEmpty(),style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("›",style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }
        if (section == "General") item {
            WgCard(profileSectionTitle("General")) {
                WgText(stringResource(R.string.editor_profile_name),read("name")) { write("name",it) }
                WgChoice(stringResource(R.string.editor_protocol),if (awg) "awg" else "wg",listOf("wg" to "WireGuard","awg" to "AmneziaWG")) {
                    if (it == "awg") { write("wgTransport", ""); write("wgTcpByeDpiStrategy", ""); write("wgStealthServerName", ""); toggle("wgStealthRecordFragment", false); toggle("wgStealthFragment", false); write("wgStealthPadding", "0"); write("wgStealthFingerprint", ""); write("wgStealthTimeout", "0") }
                    toggle("awgEnabled",it == "awg")
                }
                if (!awg) {
                    WgChoice(stringResource(R.string.wg_transport), transport.ifBlank { "udp" },
                        listOf("udp" to stringResource(R.string.wg_transport_udp), "proton_tcp" to "Proton TCP", "proton_tcp_byedpi" to "Proton TCP + ByeDPI (S14 Preview)", "proton_stealth" to "Proton Stealth")) {
                        write("wgTransport", if (it == "udp") "" else it)
                         if (it != "proton_tcp_byedpi") write("wgTcpByeDpiStrategy", "")
                        if (it == "proton_stealth") {
                            if (read("wgStealthServerName").isBlank()) write("wgStealthServerName", "auto")
                        } else { write("wgStealthServerName", ""); toggle("wgStealthRecordFragment", false); toggle("wgStealthFragment", false); write("wgStealthPadding", "0"); write("wgStealthFingerprint", ""); write("wgStealthTimeout", "0") }
                    }
                    if (transport == "proton_tcp_byedpi") {
                        WgChoice(stringResource(R.string.s14_tcp_strategy), read("wgTcpByeDpiStrategy").ifBlank { "split" },
                            listOf("baseline", "split", "split_multi", "adaptive").map { it to it }) {
                            write("wgTcpByeDpiStrategy", it)
                        }
                    }
                    if (transport == "proton_stealth") {
                        WgText(stringResource(R.string.wg_proton_stealth_sni), read("wgStealthServerName")) { write("wgStealthServerName", it) }
                        Text(stringResource(R.string.wg_proton_stealth_hint), style = MaterialTheme.typography.bodySmall)
                        WgToggle(stringResource(R.string.wg_proton_stealth_record_fragment), checked("wgStealthRecordFragment")) { toggle("wgStealthRecordFragment", it) }
                        Text(stringResource(R.string.wg_proton_stealth_record_fragment_hint), style = MaterialTheme.typography.bodySmall)
                        WgToggle(stringResource(R.string.wg_proton_stealth_fragment), checked("wgStealthFragment")) { toggle("wgStealthFragment", it) }
                        WgChoice(stringResource(R.string.wg_proton_stealth_fingerprint), read("wgStealthFingerprint").ifBlank { "auto" },
                            listOf("auto" to stringResource(R.string.wg_proton_stealth_auto), "chrome_133" to "Chrome 133", "chrome_120_pq" to "Chrome 120 PQ", "chrome_115_pq" to "Chrome 115 PQ", "go" to "Go TLS")) {
                            write("wgStealthFingerprint", if (it == "auto") "" else it)
                            if (it == "go") write("wgStealthPadding", "0")
                        }
                        if (read("wgStealthFingerprint") != "go") {
                            WgText(stringResource(R.string.wg_proton_stealth_padding), read("wgStealthPadding")) { write("wgStealthPadding", it) }
                        }
                        WgText(stringResource(R.string.wg_proton_stealth_timeout), read("wgStealthTimeout")) { write("wgStealthTimeout", it) }
                    }
                    if (transport == "proton_tcp") Text(stringResource(R.string.wg_proton_tcp_hint),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (section == "Interface") item {
            WgCard(profileSectionTitle("Interface")) {
                WgText(stringResource(R.string.editor_local_address),read("localAddress")) { write("localAddress",it) }
                WgText(stringResource(R.string.editor_private_key),read("privateKey"),true) { write("privateKey",it) }
                WgToggle(stringResource(R.string.editor_system_interface),checked("system")) { toggle("system",it) }
                if (!awg && checked("system")) WgText(stringResource(R.string.editor_interface_name),read("wgInterfaceName")) { write("wgInterfaceName",it) }
                WgText(stringResource(R.string.editor_listen_port),read("wgListenPort")) { write("wgListenPort",it) }
                WgToggle(stringResource(R.string.editor_automatic_mtu), autoMtu) { enabled ->
                    write("mtu", if (enabled) "0" else estimatedMtu.toString())
                }
                if (autoMtu) {
                    OutlinedTextField(
                        value = estimatedMtu.toString(), onValueChange = {},
                        modifier = Modifier.fillMaxWidth(), readOnly = true,
                        label = { Text("MTU") },
                        supportingText = { Text(stringResource(R.string.editor_calculated_from_protocol_settings_not_measured_network_mtu)) }
                    )
                } else {
                    WgText("MTU",read("mtu")) { write("mtu",it) }
                }
                if (autoMtu && awg && s4 > 128) {
                    Text(stringResource(R.string.editor_s4_exceeds_the_automatic_mtu_padding_budget_fragmentation_may_occur_even_at_mtu_1280),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                WgText(stringResource(R.string.editor_workers),read("workers")) { write("workers",it) }
            }
        }
        if (section == "Peers") item {
            WgCard(profileSectionTitle("Peers")) {
                WgText(stringResource(R.string.editor_endpoint_address),read("serverAddress")) { write("serverAddress",it) }
                WgText(stringResource(R.string.editor_endpoint_port),read("serverPort")) { write("serverPort",it) }
                WgText(stringResource(R.string.editor_public_key),read("peerPublicKey")) { write("peerPublicKey",it) }
                WgText(stringResource(R.string.editor_pre_shared_key),read("peerPreSharedKey"),true) { write("peerPreSharedKey",it) }
                WgText(stringResource(R.string.editor_allowed_ips),read("wgAllowedIps")) { write("wgAllowedIps",it) }
                WgText(stringResource(R.string.editor_persistent_keepalive),read("persistentKeepalive")) { write("persistentKeepalive",it) }
                if (!awg) WgText(stringResource(R.string.profile_reserved_wireguard_warp),read("reserved")) { write("reserved",it) }
                if (!awg) WgPeers(read("wgExtraPeers")) { write("wgExtraPeers",it) }
            }
        }
        if (section == "Advanced") item {
            WgCard("UDP & NAT") {
                WgText(stringResource(R.string.editor_udp_timeout),read("udpTimeout")) { write("udpTimeout",it) }
                if (!awg) {
                WgChoice(stringResource(R.string.editor_udp_mapping),read("wgUdpMapping"),natModes) { write("wgUdpMapping",it) }
                WgChoice(stringResource(R.string.editor_udp_filtering),read("wgUdpFiltering"),natModes) { write("wgUdpFiltering",it) }
                WgText(stringResource(R.string.editor_udp_nat_max),read("wgUdpNatMax")) { write("wgUdpNatMax",it) }
                WgText(stringResource(R.string.editor_preallocated_buffers_per_pool),read("wgBuffers")) { write("wgBuffers",it) }
                WgToggle(stringResource(R.string.editor_disable_pauses),checked("wgDisablePauses")) { toggle("wgDisablePauses",it) }
                }
            }
        }
        if (section == "Advanced" && !awg) item {
            WgCard(stringResource(R.string.profile_dialer_settings)) {
                WgDialer(read("wgDialer")) { write("wgDialer",it) }
            }
        }
        if (section == "Advanced") item {
            WgCard(stringResource(R.string.profile_import_export)) {
                FilledTonalButton(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_import_conf)) }
                OutlinedButton(onClick = onExport, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_export_conf)) }
            }
        }
        if (awg) {
            val groups = mapOf(
                "Junk packets" to listOf("Jc" to "awgJc","Jmin" to "awgJmin","Jmax" to "awgJmax"),
                "Packet padding" to (1..4).map { "S$it" to "awgS$it" },
                "Header obfuscation" to (1..4).map { "H$it" to "awgH$it" },
                "AWG 2.0" to (1..5).map { "I$it" to "awgI$it" },
                "AWG 3.1" to listOf(context.getString(R.string.profile_header_protection_key) to "awgHpk",context.getString(R.string.awg_content_padding_addition) to "awgCpa",context.getString(R.string.awg_rekey_after_time) to "awgRekeyAfter",context.getString(R.string.awg_rekey_timeout) to "awgRekeyTimeout",context.getString(R.string.awg_reject_after_time) to "awgRejectAfter",context.getString(R.string.awg_keepalive_timeout) to "awgKeepaliveTimeout",context.getString(R.string.awg_max_handshake_attempts) to "awgMaxHandshake")
            )
            val selectedGroups = if (section == "AWG 1.0") listOf("Junk packets", "Packet padding", "Header obfuscation") else listOf(section)
            selectedGroups.forEach { group -> groups[group]?.let { fields ->
                item {
                    val title = when (group) {
                        "Junk packets" -> stringResource(R.string.generator_junk_packets)
                        "Packet padding" -> stringResource(R.string.profile_packet_padding)
                        "Header obfuscation" -> stringResource(R.string.profile_header_obfuscation)
                        else -> group
                    }
                    WgCard(title) {
                        if (group == "AWG 2.0") {
                            WgChoice(stringResource(R.string.awg_native_protocol), read("awgIp"),
                                listOf("" to "CPS (I1–I5)", "quic" to "QUIC", "dns" to "DNS", "stun" to "STUN", "sip" to "SIP")) {
                                write("awgIp", it)
                                if (it != "quic") write("awgIb", "")
                                if (it.isEmpty()) write("awgId", "")
                            }
                            if (read("awgIp").isNotEmpty()) {
                                if (read("awgIp") != "stun" || read("awgId").isNotEmpty()) {
                                    WgText(stringResource(R.string.awg_native_domain), read("awgId")) { write("awgId", it) }
                                }
                                if (read("awgIp") == "quic") {
                                    WgChoice(stringResource(R.string.awg_native_browser), read("awgIb"),
                                        listOf("" to "Generic", "chrome" to "Chrome", "firefox" to "Firefox")) { write("awgIb", it) }
                                }
                                Text(stringResource(R.string.awg_native_hint), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        fields.forEach { (label,key) -> WgText(label,read(key),key == "awgHpk") { write(key,it) } }
                        if (section == "AWG 3.1") {
                            WgToggle(stringResource(R.string.editor_random_trailers),checked("awgRandomTrailers")) { toggle("awgRandomTrailers",it) }
                            WgToggle(stringResource(R.string.editor_disable_cookies),checked("awgDisableCookies")) { toggle("awgDisableCookies",it) }
                        }
                    }
                }
            } }
        }
        if (error != null) item { Text(error,color = MaterialTheme.colorScheme.error) }
        if (section.isEmpty()) item {
            Button(onClick = onSave, modifier = Modifier.fillMaxWidth(), enabled = error == null) { Text(stringResource(R.string.editor_save_profile)) }
        }
    }
    }
}

@Composable private fun WgCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title,style = MaterialTheme.typography.titleLarge,color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}
@Composable private fun WgText(label: String, value: String, secret: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value,change,Modifier.fillMaxWidth(),label = { Text(label) },maxLines = 6, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}
@Composable private fun WgToggle(label: String,value: Boolean,change: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f)); Switch(value,change)
    }
}
@Composable private fun WgChoice(label: String,value: String,options: List<Pair<String,String>>,change: (String)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true },modifier = Modifier.fillMaxWidth()) { Text(label + ": " + (options.firstOrNull { it.first == value }?.second ?: value)) }
        DropdownMenu(expanded,{ expanded = false }) {
            options.forEach { (key,title) -> DropdownMenuItem(text = { Text(title) },onClick = { change(key); expanded = false }) }
        }
    }
}

@Composable private fun WgDialer(raw: String, change: (String)->Unit) {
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
            WgText(label,json.opt(key)?.toString().orEmpty()) { update(key,it.takeIf { v -> v.isNotBlank() }) }
        }
        for ((key,label) in linkedMapOf(
            "bind_address_no_port" to stringResource(R.string.profile_bind_address_without_port),
            "reuse_addr" to stringResource(R.string.profile_reuse_address),
            "tcp_fast_open" to "TCP Fast Open",
            "tcp_multi_path" to "Multipath TCP",
            "disable_tcp_keep_alive" to stringResource(R.string.profile_disable_tcp_keepalive),
            "udp_fragment" to stringResource(R.string.profile_udp_fragmentation)
        )) {
            WgChoice(label,json.opt(key)?.toString().orEmpty(),listOf("" to stringResource(R.string.routing_logic_default),"true" to stringResource(R.string.sc_ui_enabled),"false" to stringResource(R.string.sc_ui_disabled))) {
                update(key,it.takeIf { v -> v.isNotBlank() }?.toBooleanStrict())
            }
        }
        WgChoice(stringResource(R.string.editor_network_strategy),json.optString("network_strategy"),listOf("" to stringResource(R.string.profile_unset),"default" to stringResource(R.string.routing_logic_default),"fallback" to stringResource(R.string.profile_fallback),"hybrid" to stringResource(R.string.profile_hybrid))) { update("network_strategy",it.takeIf { v -> v.isNotBlank() }) }
        for ((key,label) in listOf("network_type" to stringResource(R.string.profile_network_types),"fallback_network_type" to stringResource(R.string.profile_fallback_network_types))) {
            val values = json.optJSONArray(key)
            val selected = if (values != null) (0 until values.length()).map { values.optString(it) }.toSet() else setOf(json.optString(key)).filter { it.isNotBlank() }.toSet()
            Text(label,style = MaterialTheme.typography.titleSmall)
            for (type in listOf("wifi","cellular","ethernet","other")) {
                WgToggle(type,type in selected) { enabled ->
                    val next = if (enabled) selected + type else selected - type
                    update(key,if (next.isEmpty()) null else org.json.JSONArray(next.toList()))
                }
            }
        }
        var resolver by remember(raw) { mutableStateOf(json.opt("domain_resolver")?.toString().orEmpty()) }
        var resolverError by remember { mutableStateOf<Int?>(null) }
        WgText(stringResource(R.string.editor_domain_resolver_tag_or_json),resolver) { resolver = it; resolverError = null }
        resolverError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        OutlinedButton(onClick = {
            runCatching {
                val value = resolver.trim()
                val parsed = when {
                    value.isBlank() -> null
                    value.startsWith("{") -> org.json.JSONObject(value)
                    else -> value
                }
                if (parsed is org.json.JSONObject && parsed.optString("server").isBlank()) {
                    resolverError = R.string.profile_dns_server_tag_is_required
                    return@OutlinedButton
                }
                update("domain_resolver", parsed)
            }.onSuccess { resolverError = null }.onFailure { resolverError = R.string.profile_invalid_domain_resolver }
        },modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_apply_domain_resolver)) }
    }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) stringResource(R.string.profile_hide_extra_json) else stringResource(R.string.profile_show_extra_json)) }
    if (advanced || json == null) WgText(stringResource(R.string.editor_dialer_extra_json),raw,change = change)
}

@Composable private fun WgPeers(raw: String, change: (String)->Unit) {
    val peers = remember(raw) { runCatching { org.json.JSONArray(raw.ifBlank { "[]" }) }.getOrNull() }
    var editing by remember { mutableStateOf<Int?>(null) }
    var removing by remember { mutableStateOf<Int?>(null) }
    if (peers == null) {
        Text(stringResource(R.string.editor_invalid_additional_peers_json),color = MaterialTheme.colorScheme.error)
        WgText(stringResource(R.string.editor_peers_json),raw,change = change)
        return
    }
    for (index in 0 until peers.length()) {
        val peer = peers.optJSONObject(index)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.profile_wireguard_peer_number, index + 2),style = MaterialTheme.typography.titleMedium)
                Text(peer?.optString("address").orEmpty().let { address ->
                    if (address.isBlank()) stringResource(R.string.profile_no_endpoint) else "$address:${peer?.optInt("port") ?: 0}"
                })
                Text(stringResource(R.string.wg_peer_allowed_ips, peer?.optJSONArray("allowed_ips")?.toString() ?: "—"),style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { editing = index }) { Text(stringResource(R.string.editor_edit)) }
                    TextButton(onClick = { removing = index }) { Text(stringResource(R.string.editor_remove),color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    FilledTonalButton(onClick = { editing = peers.length() },modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_add_peer)) }
    removing?.let { index ->
        AlertDialog(onDismissRequest = { removing = null },title = { Text(stringResource(R.string.editor_remove_peer)) },
            text = { Text(stringResource(R.string.profile_wireguard_peer_remove, index + 2)) },
            confirmButton = { TextButton(onClick = {
                val copy = org.json.JSONArray(peers.toString())
                copy.remove(index)
                change(copy.toString())
                removing = null
            }) { Text(stringResource(R.string.editor_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.editor_cancel)) } })
    }
    editing?.let { index ->
        val existing = peers.optJSONObject(index)
        key(index) {
            var address by remember { mutableStateOf(existing?.optString("address").orEmpty()) }
            var port by remember { mutableStateOf(existing?.optString("port") ?: "0") }
            var publicKey by remember { mutableStateOf(existing?.optString("public_key").orEmpty()) }
            var psk by remember { mutableStateOf(existing?.optString("pre_shared_key").orEmpty()) }
            var ips by remember { mutableStateOf(existing?.optJSONArray("allowed_ips")?.let { a -> (0 until a.length()).joinToString(", ") { a.optString(it) } } ?: "0.0.0.0/0, ::/0") }
            var keepalive by remember { mutableStateOf(existing?.optString("persistent_keepalive_interval") ?: "0") }
            val routes = ips.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            val valid = publicKey.isNotBlank() && routes.isNotEmpty() && port.toIntOrNull()?.let { it in 0..65535 } == true && keepalive.toIntOrNull()?.let { it in 0..65535 } == true
            AlertDialog(onDismissRequest = { editing = null },
                title = { Text(if (existing == null) stringResource(R.string.editor_add_peer) else stringResource(R.string.profile_edit_peer)) },
                text = {
                    LazyColumn(Modifier.heightIn(max = 440.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { WgText(stringResource(R.string.editor_endpoint_address),address) { address = it } }
                        item { WgText(stringResource(R.string.editor_endpoint_port),port) { port = it } }
                        item { WgText(stringResource(R.string.editor_public_key),publicKey) { publicKey = it } }
                        item { WgText(stringResource(R.string.editor_pre_shared_key),psk,true) { psk = it } }
                        item { WgText(stringResource(R.string.editor_allowed_ips),ips) { ips = it } }
                        item { WgText(stringResource(R.string.editor_persistent_keepalive),keepalive) { keepalive = it } }
                    }
                },
                confirmButton = { TextButton(enabled = valid,onClick = {
                    val obj = org.json.JSONObject(existing?.toString() ?: "{}")
                    obj.put("address",address.trim()).put("port",port.toInt()).put("public_key",publicKey.trim())
                        .put("pre_shared_key",psk.trim()).put("allowed_ips",org.json.JSONArray(routes))
                        .put("persistent_keepalive_interval",keepalive.toInt())
                    val copy = org.json.JSONArray(peers.toString())
                    copy.put(index,obj)
                    change(copy.toString())
                    editing = null
                }) { Text(stringResource(R.string.editor_save)) } },
                dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.editor_cancel)) } })
        }
    }
}

@Composable
private fun awgIssueMessage(issue: AwgValidation.Issue): String {
    val resource = when (issue.problem) {
        AwgValidation.Problem.JUNK -> R.string.awg_error_junk
        AwgValidation.Problem.JUNK_ORDER -> R.string.awg_error_junk_order
        AwgValidation.Problem.PADDING -> R.string.awg_error_padding
        AwgValidation.Problem.HEADER_RANGE -> R.string.awg_error_header_range
        AwgValidation.Problem.HEADER_OVERLAP -> R.string.awg_error_header_overlap
        AwgValidation.Problem.RANGE -> R.string.awg_error_range
        AwgValidation.Problem.HEADER_KEY -> R.string.awg_error_header_key
        AwgValidation.Problem.HEADER_PADDING -> R.string.awg_error_header_padding
        AwgValidation.Problem.SIGNATURE_LINE -> R.string.awg_error_signature_line
        AwgValidation.Problem.SIGNATURE_TEXT -> R.string.awg_error_signature_text
        AwgValidation.Problem.SIGNATURE_CLOSING -> R.string.awg_error_signature_closing
        AwgValidation.Problem.SIGNATURE_TAG -> R.string.awg_error_signature_tag
        AwgValidation.Problem.SIGNATURE_TAG_UNKNOWN -> R.string.awg_error_signature_tag_unknown
        AwgValidation.Problem.SIGNATURE_HEX_ARG -> R.string.awg_error_signature_hex_arg
        AwgValidation.Problem.SIGNATURE_HEX_VALUE -> R.string.awg_error_signature_hex_value
        AwgValidation.Problem.SIGNATURE_INTEGER -> R.string.awg_error_signature_integer
        AwgValidation.Problem.SIGNATURE_LENGTH -> R.string.awg_error_signature_length
        AwgValidation.Problem.SIGNATURE_TAG_LIMIT -> R.string.awg_error_signature_tag_limit
        AwgValidation.Problem.SIGNATURE_NO_ARG -> R.string.awg_error_signature_no_arg
        AwgValidation.Problem.SIGNATURE_LIMIT -> R.string.awg_error_signature_limit
    }
    if (issue.problem == AwgValidation.Problem.RANGE) {
        val field = issue.arguments.single().toString()
        val label = when (field) {
            "Content padding addition" -> stringResource(R.string.awg_content_padding_addition)
            "Rekey after time" -> stringResource(R.string.awg_rekey_after_time)
            "Rekey timeout" -> stringResource(R.string.awg_rekey_timeout)
            "Reject after time" -> stringResource(R.string.awg_reject_after_time)
            "Keepalive timeout" -> stringResource(R.string.awg_keepalive_timeout)
            "Max handshake attempts" -> stringResource(R.string.awg_max_handshake_attempts)
            else -> field
        }
        return stringResource(resource, label)
    }
    return stringResource(resource, *issue.arguments)
}
