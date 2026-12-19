package com.niefigger.hub.fmt.wireguard

import com.niefigger.hub.SingBoxOptions
import com.niefigger.hub.util.Util
import com.niefigger.hub.util.listByLineOrComma

fun genReserved(anyStr: String): String {
    try {
        val list = anyStr.listByLineOrComma()
        val ba = ByteArray(3)
        if (list.size == 3) {
            list.forEachIndexed { index, s ->
                val i = s
                    .replace("[", "")
                    .replace("]", "")
                    .replace(" ", "")
                    .toIntOrNull() ?: return anyStr
                if (i !in 0..255) return anyStr
                ba[index] = i.toByte()
            }
            return Util.b64EncodeOneLine(ba)
        } else {
            return anyStr
        }
    } catch (e: Exception) {
        return anyStr
    }
}

/** "1,2,3" / "[1, 2, 3]" or the base64 form -> three bytes */
fun reservedBytes(text: String): List<Int>? {
    val t = text.trim()
    if (t.isEmpty()) return null
    // Accept exactly three decimal bytes, with optional surrounding brackets.
    // No filtering of invalid tokens, and no silent truncation.
    val raw = t.removeSurrounding("[", "]")
    val fields = raw.split(',', '\n').map { it.trim() }
    if (fields.size == 3) {
        val nums = fields.map { it.toIntOrNull() ?: return null }
        return nums.takeIf { it.all { n -> n in 0..255 } }
    }
    // Exactly three bytes encode to four Base64 characters with no padding.
    // Decode here so the parser works on Android API 24 and in JVM tests.
    if (t.length != 4) return null
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val digits = t.replace('-', '+').replace('_', '/').map { alphabet.indexOf(it) }
    if (digits.any { it < 0 }) return null
    return listOf((digits[0] shl 2) or (digits[1] shr 4),
        ((digits[1] and 15) shl 4) or (digits[2] shr 2),
        ((digits[2] and 3) shl 6) or digits[3])
}

/** A nonzero Reserved is supported only on a plain single-peer tunnel. */
fun wireGuardReservedError(raw: String, extraPeers: String): String? {
    if (raw.isBlank()) return null
    val bytes = reservedBytes(raw) ?: return "Reserved must contain exactly three bytes (0–255 or Base64)."
    if (bytes.all { it == 0 }) return null
    val count = runCatching { org.json.JSONArray(extraPeers.ifBlank { "[]" }).length() }.getOrNull()
        ?: return "Invalid additional peers JSON."
    return if (count != 0) "Reserved requires a single WireGuard peer." else null
}

/** Estimate the initial tunnel MTU, not the actual path MTU.
 * Preserve explicit values and the existing manual default (1280).
 * S4 adds bytes to each AWG transport packet; never use stale S4 for plain WG.
 */
fun automaticWireGuardMtu(isAmnezia: Boolean, s4: Int): Int =
    (1408 - if (isAmnezia) s4.coerceIn(0, 65535) else 0).coerceAtLeast(1280)

fun effectiveWireGuardMtu(bean: WireGuardBean): Int {
    require(bean.mtu in 0..65535) { "Invalid WireGuard MTU" }
    return if (bean.mtu == 0) automaticWireGuardMtu(bean.isAmnezia, bean.awgS4) else bean.mtu
}

/** "10.0.0.2" -> "10.0.0.2/32", "fd00::2" -> "fd00::2/128"; prefixes are kept. */
private fun String.asPrefix(): String {
    val v = trim()
    if (v.contains("/")) return v
    return if (v.contains(":")) "$v/128" else "$v/32"
}

/**
 * sing-box >= 1.13 removed the WireGuard outbound: WireGuard (and AmneziaWG, which is
 * the same endpoint with an `amnezia` block) is an endpoint now.
 *
 * The bundled patched core supports Reserved for plain single-peer WireGuard (WARP).
 */
fun buildSingBoxEndpointWireguardBean(bean: WireGuardBean, fastHandshakeRetry: Boolean = false): SingBoxOptions.Endpoint_WireGuardOptions {
    requireValidWireGuardTransport(bean)
    return SingBoxOptions.Endpoint_WireGuardOptions().apply {
        type = "wireguard"
        if (isProtonStreamTransport(bean.wgTransport)) transport = bean.wgTransport
        if (bean.wgTransport == "proton_tcp_byedpi" && !bean.wgTcpByeDpiStrategy.isNullOrEmpty()) {
            proton_tcp_byedpi_strategy = bean.wgTcpByeDpiStrategy
        }
        if (bean.wgTransport == "proton_stealth") {
            proton_stealth_server_name = bean.wgStealthServerName
            if (bean.wgStealthRecordFragment) proton_stealth_record_fragment = true
            if (bean.wgStealthPadding != 0) proton_stealth_padding = bean.wgStealthPadding
            if (bean.wgStealthFragment) proton_stealth_fragment = bean.wgStealthFragment
            if (bean.wgStealthFingerprint.isNotEmpty()) proton_stealth_fingerprint = bean.wgStealthFingerprint
            if (bean.wgStealthTimeout != 0) proton_stealth_timeout = bean.wgStealthTimeout
        }
        address = bean.localAddress.listByLineOrComma().map { it.asPrefix() }
        private_key = bean.privateKey
        mtu = effectiveWireGuardMtu(bean)
        if (bean.system) system = true
        if (bean.workers > 0) workers = bean.workers
        bean.udpTimeout.trim().takeIf { it.isNotEmpty() }?.let { udp_timeout = it }
        require(bean.wgListenPort in 0..65535) { "Invalid WireGuard listen port" }
        require(bean.persistentKeepalive in 0..65535) { "Invalid WireGuard keepalive" }
        if (bean.wgListenPort > 0) _hack_config_map["listen_port"] = bean.wgListenPort
        val warpReserved = if (bean.isAmnezia) null else {
            wireGuardReservedError(bean.reserved, bean.wgExtraPeers)?.let { throw IllegalArgumentException(it) }
            reservedBytes(bean.reserved)?.takeIf { it.any { n -> n != 0 } }
        }
        peers = listOf(SingBoxOptions.Endpoint_WireGuardPeer().apply {
            if (warpReserved != null) reserved = warpReserved
            address = bean.serverAddress
            port = bean.serverPort
            public_key = bean.peerPublicKey
            if (bean.peerPreSharedKey.isNotBlank()) pre_shared_key = bean.peerPreSharedKey
            allowed_ips = bean.wgAllowedIps.listByLineOrComma().filter { it.isNotBlank() }.map { it.asPrefix() }.also {
                require(it.isNotEmpty()) { "WireGuard Allowed IPs required" }
            }
            // A zero interval explicitly disables periodic keepalive.
            if (bean.persistentKeepalive > 0) persistent_keepalive_interval = bean.persistentKeepalive
        })
        if (!bean.isAmnezia) {
            if (bean.wgDialer.isNotBlank()) {
                val dialer = org.json.JSONObject(bean.wgDialer)
                val allowed = setOf("bind_interface", "inet4_bind_address", "inet6_bind_address",
                    "bind_address_no_port", "protect_path", "routing_mark", "reuse_addr", "netns",
                    "connect_timeout", "tcp_fast_open", "tcp_multi_path", "disable_tcp_keep_alive",
                    "tcp_keep_alive", "tcp_keep_alive_interval", "udp_fragment", "domain_resolver",
                    "network_strategy", "network_type", "fallback_network_type", "fallback_delay")
                fun native(value: Any): Any? = when (value) {
                    org.json.JSONObject.NULL -> null
                    is org.json.JSONObject -> value.keys().asSequence().associateWith { native(value.get(it)) }
                    is org.json.JSONArray -> (0 until value.length()).map { native(value.get(it)) }
                    else -> value
                }
                require(dialer.optString("network_strategy").isBlank() || listOf("bind_interface", "inet4_bind_address", "inet6_bind_address").none { dialer.optString(it).isNotBlank() }) { "Network strategy conflicts with interface or IP binding" }
                for (key in dialer.keys()) {
                    require(key in allowed) { "Unsupported WireGuard dialer field: $key" }
                    val value = dialer.get(key)
                    if (key == "routing_mark") {
                        val raw = value.toString().trim()
                        val hex = raw.startsWith("0x", ignoreCase = true)
                        val mark = if (hex) raw.substring(2).toLongOrNull(16) else raw.toLongOrNull()
                        require(mark != null && mark in 0L..4294967295L) { "Invalid routing mark" }
                        _hack_config_map[key] = if (hex) "0x" + mark.toString(16) else mark
                    } else native(value)?.let { _hack_config_map[key] = it }
                }
            }
            require(bean.wgUdpNatMax >= 0 && bean.wgBuffers >= 0) { "Invalid WireGuard resource limits" }
            if (bean.system && bean.wgInterfaceName.isNotBlank()) _hack_config_map["name"] = bean.wgInterfaceName.trim()
            val natModes = setOf("endpoint_independent", "address_dependent", "address_and_port_dependent")
            listOf("udp_mapping" to bean.wgUdpMapping, "udp_filtering" to bean.wgUdpFiltering).forEach { (key, value) ->
                if (value.isNotBlank()) {
                    require(value in natModes) { "Invalid WireGuard NAT behavior" }
                    _hack_config_map[key] = value
                }
            }
            if (bean.wgUdpNatMax > 0) _hack_config_map["udp_nat_max"] = bean.wgUdpNatMax
            if (bean.wgBuffers > 0) _hack_config_map["preallocated_buffers_per_pool"] = bean.wgBuffers
            if (bean.wgDisablePauses) _hack_config_map["disable_pauses"] = true
            if (bean.wgExtraPeers.isNotBlank()) {
                val extra = org.json.JSONArray(bean.wgExtraPeers)
                peers = peers + (0 until extra.length()).map { index ->
                    val peer = extra.getJSONObject(index)
                    SingBoxOptions.Endpoint_WireGuardPeer().apply {
                        address = peer.optString("address")
                        port = peer.optInt("port", 0).also { require(it in 0..65535) }
                        public_key = peer.getString("public_key").also { require(it.isNotBlank()) }
                        pre_shared_key = peer.optString("pre_shared_key")
                        val ips = peer.getJSONArray("allowed_ips")
                        allowed_ips = (0 until ips.length()).map { ips.getString(it).asPrefix() }.also { require(it.isNotEmpty()) }
                        persistent_keepalive_interval = peer.optInt("persistent_keepalive_interval", 0).also { require(it in 0..65535) }
                    }
                }
            }
        }
        if (bean.isAmnezia) {
            AwgValidation.requireValid(bean)
            amnezia = SingBoxOptions.Endpoint_WireGuardAmnezia().apply {
                if (bean.awgJc > 0) jc = bean.awgJc
                if (bean.awgJmin > 0) jmin = bean.awgJmin
                if (bean.awgJmax > 0) jmax = bean.awgJmax
                if (bean.awgS1 > 0) s1 = bean.awgS1
                if (bean.awgS2 > 0) s2 = bean.awgS2
                if (bean.awgS3 > 0) s3 = bean.awgS3
                if (bean.awgS4 > 0) s4 = bean.awgS4
                bean.awgH1.trim().takeIf { it.isNotEmpty() }?.let { h1 = it }
                bean.awgH2.trim().takeIf { it.isNotEmpty() }?.let { h2 = it }
                bean.awgH3.trim().takeIf { it.isNotEmpty() }?.let { h3 = it }
                bean.awgH4.trim().takeIf { it.isNotEmpty() }?.let { h4 = it }
                bean.awgIp.trim().takeIf { it.isNotEmpty() }?.let { ip = it }
                bean.awgId.trim().takeIf { it.isNotEmpty() }?.let { id = it }
                bean.awgIb.trim().takeIf { it.isNotEmpty() }?.let { ib = it }
                bean.awgI1.trim().takeIf { it.isNotEmpty() }?.let { i1 = it }
                bean.awgI2.trim().takeIf { it.isNotEmpty() }?.let { i2 = it }
                bean.awgI3.trim().takeIf { it.isNotEmpty() }?.let { i3 = it }
                bean.awgI4.trim().takeIf { it.isNotEmpty() }?.let { i4 = it }
                bean.awgI5.trim().takeIf { it.isNotEmpty() }?.let { i5 = it }
                bean.awgHpk.trim().takeIf { it.isNotEmpty() }?.let { header_protection_key = it }
                bean.awgCpa.trim().takeIf { it.isNotEmpty() }?.let { content_padding_addition = it }
                bean.awgRekeyAfter.trim().takeIf { it.isNotEmpty() }?.let { rekey_after_time = it }
                // The core accepts whole seconds and adds up to 333ms of jitter.
                // Use 2s for an approximately 2–2.33s retry (within the 3s target).
                // Preserve explicit advanced AWG timing settings and exported configs.
                bean.awgRekeyTimeout.trim().takeIf { it.isNotEmpty() }?.let { rekey_timeout = it }
                    ?: run { if (fastHandshakeRetry) rekey_timeout = "2" }
                bean.awgRejectAfter.trim().takeIf { it.isNotEmpty() }?.let { reject_after_time = it }
                bean.awgKeepaliveTimeout.trim().takeIf { it.isNotEmpty() }?.let { keepalive_timeout = it }
                bean.awgMaxHandshake.trim().takeIf { it.isNotEmpty() }?.let { max_handshake_attempts = it }
                if (bean.awgRandomTrailers) random_trailers = true
                if (bean.awgDisableCookies) disable_cookies = true
            }
        }
    }
}
