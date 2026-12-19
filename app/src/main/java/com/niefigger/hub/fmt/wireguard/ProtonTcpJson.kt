package com.niefigger.hub.fmt.wireguard

import com.niefigger.hub.util.JavaUtil
import org.json.JSONArray
import org.json.JSONObject

/** Editable subset of native NF Core Proton TCP endpoint JSON.
 * Reject unrepresentable fields instead of silently changing transport semantics.
 */
internal object ProtonTcpJson {
    // Route retired S14 documents to the strict parser, not the generic outbound fallback.
    private fun isRetired(node: JSONObject) =
        node.opt("transport") == "proton_tcp_byedpi" || node.has("proton_tcp_byedpi_strategy")
    fun isProton(node: JSONObject) = node.opt("type") == "wireguard" &&
        ((node.opt("transport") as? String)?.let(::isProtonStreamTransport) == true || isRetired(node))
    private val dialerFields = setOf("bind_interface", "inet4_bind_address", "inet6_bind_address",
        "bind_address_no_port", "protect_path", "routing_mark", "reuse_addr", "netns",
        "connect_timeout", "tcp_fast_open", "tcp_multi_path", "disable_tcp_keep_alive",
        "tcp_keep_alive", "tcp_keep_alive_interval", "udp_fragment", "domain_resolver",
        "network_strategy", "network_type", "fallback_network_type", "fallback_delay")
    private val fields = setOf("type", "tag", "remarks", "ps", "transport", "proton_stealth_server_name", "proton_stealth_record_fragment", "proton_stealth_padding", "proton_stealth_fragment", "proton_stealth_fingerprint", "proton_stealth_timeout", "address", "private_key", "mtu",
        "peers", "system", "name", "workers", "udp_timeout", "listen_port", "udp_mapping", "udp_filtering",
        "udp_nat_max", "preallocated_buffers_per_pool", "disable_pauses")
    private fun text(node: JSONObject, key: String, default: String = ""): String =
        if (!node.has(key)) default else node.opt(key) as? String ?: error("Invalid WireGuard string")
    private fun number(node: JSONObject, key: String, default: Int = 0): Int {
        if (!node.has(key)) return default
        val value = node.opt(key) as? Number ?: error("Invalid WireGuard number")
        require(value.toDouble() == value.toInt().toDouble() && value.toInt() >= 0)
        return value.toInt()
    }
    private fun flag(node: JSONObject, key: String): Boolean =
        if (!node.has(key)) false else node.opt(key) as? Boolean ?: error("Invalid WireGuard flag")
    private fun addresses(node: JSONObject, key: String): String {
        val raw = node.opt(key)
        val list = when (raw) {
            is String -> listOf(raw)
            is JSONArray -> (0 until raw.length()).map { raw.opt(it) as? String ?: error("Invalid WireGuard address") }
            else -> error("Missing WireGuard addresses")
        }
        require(list.isNotEmpty() && list.all { it.isNotBlank() })
        return list.joinToString(", ")
    }
    fun parse(node: JSONObject, displayName: String): WireGuardBean {
        require(isProton(node))
        return parseEndpoint(node, displayName)
    }

    /** Only used for the bounded generated catalog output, including plain UDP. */
    internal fun parseGenerated(node: JSONObject): WireGuardBean {
        require(node.opt("type") == "wireguard")
        require(!node.has("transport") || node.opt("transport") == "udp" || isProton(node))
        return parseEndpoint(node, node.getString("tag"))
    }

    private fun parseEndpoint(node: JSONObject, displayName: String): WireGuardBean {
        require(!isRetired(node)) { "Experimental S14 transport is retired; recreate the profile using a supported transport" }
        require(node.keys().asSequence().all { it in fields || it in dialerFields }) { "Unsupported Proton TCP endpoint field" }
        val peers = node.getJSONArray("peers")
        require(peers.length() == 1)
        val peer = peers.getJSONObject(0)
        require(peer.keys().asSequence().all { it in setOf("address", "port", "public_key", "pre_shared_key", "allowed_ips", "persistent_keepalive_interval", "reserved") })
        return WireGuardBean().apply {
            initializeDefaultValues()
            name = displayName
            wgTransport = text(node, "transport")
            wgStealthServerName = text(node, "proton_stealth_server_name")
            wgStealthRecordFragment = flag(node, "proton_stealth_record_fragment")
            wgStealthPadding = number(node, "proton_stealth_padding")
            wgStealthFragment = flag(node, "proton_stealth_fragment")
            wgStealthFingerprint = text(node, "proton_stealth_fingerprint")
            wgStealthTimeout = number(node, "proton_stealth_timeout")
            localAddress = addresses(node, "address")
            privateKey = text(node, "private_key").also { require(it.isNotBlank()) }
            serverAddress = text(peer, "address")
            serverPort = number(peer, "port")
            peerPublicKey = text(peer, "public_key").also { require(it.isNotBlank()) }
            peerPreSharedKey = text(peer, "pre_shared_key")
            wgAllowedIps = addresses(peer, "allowed_ips")
            persistentKeepalive = number(peer, "persistent_keepalive_interval")
            mtu = number(node, "mtu", 1408)
            system = flag(node, "system")
            wgInterfaceName = text(node, "name")
            workers = number(node, "workers")
            udpTimeout = text(node, "udp_timeout")
            wgListenPort = number(node, "listen_port")
            wgUdpMapping = text(node, "udp_mapping")
            wgUdpFiltering = text(node, "udp_filtering")
            wgUdpNatMax = number(node, "udp_nat_max")
            wgBuffers = number(node, "preallocated_buffers_per_pool")
            wgDisablePauses = flag(node, "disable_pauses")
            if (peer.has("reserved")) {
                val bytes = peer.getJSONArray("reserved")
                require(bytes.length() == 3 && (0..2).all { bytes.opt(it) is Number && (bytes.opt(it) as Number).toDouble() == 0.0 })
                reserved = "0,0,0"
            }
            val dialer = JSONObject()
            for (field in dialerFields) if (node.has(field)) dialer.put(field, node.get(field))
            if (dialer.length() != 0) wgDialer = dialer.toString()
            requireValidWireGuardTransport(this)
            require(mtu in 0..65535 && persistentKeepalive in 0..65535)
            buildSingBoxEndpointWireguardBean(this) // validate existing dialer and endpoint settings
        }
    }

    fun export(bean: WireGuardBean): String {
        require(isProtonStreamTransport(bean.wgTransport))
        val endpoint = buildSingBoxEndpointWireguardBean(bean)
        endpoint.tag = bean.name.ifBlank { if (bean.wgTransport == "proton_stealth") "Proton Stealth" else "Proton TCP" }
        return JavaUtil.gson.toJson(endpoint.asMap())
    }
}
