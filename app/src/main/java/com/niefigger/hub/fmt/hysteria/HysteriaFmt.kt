package com.niefigger.hub.fmt.hysteria

import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.LOCALHOST
import com.niefigger.hub.protocol.link.requireSingleShareParameters
import com.niefigger.hub.protocol.link.shareNonNegativeInt
import com.niefigger.hub.fmt.v2ray.readShareInsecure
import com.niefigger.hub.util.encoding.urlSafe
import com.niefigger.hub.util.json.getBool
import com.niefigger.hub.util.json.getIntNya
import com.niefigger.hub.util.json.getStr
import com.niefigger.hub.util.json.toStringPretty
import com.niefigger.hub.util.network.isIpAddress
import com.niefigger.hub.util.network.linkBuilder
import com.niefigger.hub.util.network.toLink
import com.niefigger.hub.SingBoxOptions
import com.niefigger.hub.util.listByLineOrComma
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.File


// hysteria://host:port?auth=123456&peer=sni.domain&insecure=1|0&upmbps=100&downmbps=100&alpn=hysteria&obfs=xplus&obfsParam=123456#remarks
fun parseHysteria1(url: String): HysteriaBean {
    val link = url.replace("hysteria://", "https://").toHttpUrlOrNull() ?: error("Invalid Hysteria link")
    link.requireSingleShareParameters("mport", "peer", "auth", "upmbps", "downmbps", "alpn", "obfs", "obfsParam", "protocol")
    return HysteriaBean().apply {
        protocolVersion = 1
        serverAddress = link.host
        serverPorts = link.port.toString()
        name = link.fragment

        link.queryParameter("mport")?.also {
            hopPortsToSingboxList(it)
            serverPorts = it
        }
        link.queryParameter("peer")?.also {
            sni = it
        }
        link.queryParameter("auth")?.takeIf { it.isNotBlank() }?.also {
            authPayloadType = HysteriaBean.TYPE_STRING
            authPayload = it
        }
        readShareInsecure(link)?.let { allowInsecure = it }
        link.shareNonNegativeInt("upmbps")?.let { uploadMbps = it }
        link.shareNonNegativeInt("downmbps")?.let { downloadMbps = it }
        link.queryParameter("alpn")?.also {
            alpn = it
        }
        val obfs = link.queryParameter("obfs").orEmpty()
        val secret = link.queryParameter("obfsParam").orEmpty()
        require(obfs in setOf("", "none", "xplus") &&
            (obfs != "xplus" || secret.isNotEmpty()) &&
            (obfs != "none" || secret.isEmpty())) { "Invalid Hysteria obfuscation" }
        obfuscation = secret
        link.queryParameter("protocol")?.also {
            require(it in setOf("udp", "faketcp", "wechat-video")) { "Unsupported Hysteria transport" }
            when (it) {
                "faketcp" -> {
                    protocol = HysteriaBean.PROTOCOL_FAKETCP
                }

                "wechat-video" -> {
                    protocol = HysteriaBean.PROTOCOL_WECHAT_VIDEO
                }
            }
        }
    }
}

/** OkHttp accepts only one numeric port. Preserve the official multi-port
 * authority separately before parsing userinfo, host and query parameters. */
internal fun normalizeHysteria2Authority(url: String): Pair<String, String?> {
    val scheme = url.substringBefore("://")
    require(scheme.equals("hysteria2", true) || scheme.equals("hy2", true)) { "Invalid Hysteria2 scheme" }
    val body = url.substringAfter("://", "")
    val end = body.indexOfFirst { it in "/?#" }.let { if (it < 0) body.length else it }
    val authority = body.substring(0, end)
    val hostStart = authority.lastIndexOf('@') + 1
    val host = authority.substring(hostStart)
    val colon = if (host.startsWith("[")) {
        val bracket = host.indexOf(']')
        require(bracket >= 0) { "Invalid Hysteria2 IPv6 host" }
        if (host.getOrNull(bracket + 1) == ':') bracket + 1 else -1
    } else host.indexOf(':')
    if (colon < 0) return "https://$body" to null
    val ports = host.substring(colon + 1)
    if (',' !in ports && '-' !in ports) return "https://$body" to null
    val ranges = hopPortsToSingboxList(ports)
    val first = ranges.first().substringBefore(':')
    val normalized = authority.substring(0, hostStart + colon + 1) + first + body.substring(end)
    return "https://$normalized" to ports
}

// hysteria2://[auth@]hostname[:port]/?[key=value]&[key=value]...
fun parseHysteria2(url: String): HysteriaBean {
    val (normalized, authorityPorts) = normalizeHysteria2Authority(url)
    val link = normalized.toHttpUrlOrNull() ?: error("invalid Hysteria2 link")
    link.requireSingleShareParameters("mport", "sni", "obfs", "obfs-password", "minPacketSize", "maxPacketSize", "upmbps", "downmbps")
    return HysteriaBean().apply {
        protocolVersion = 2
        serverAddress = link.host
        serverPorts = authorityPorts ?: link.port.toString()
        val rawAuthority = normalized.substringAfter("://").substringBefore("/").substringBefore("?").substringBefore("#")
        val hasPasswordSeparator = rawAuthority.substringBeforeLast('@', "").contains(':')
        authPayload = if (link.password.isNotEmpty() || hasPasswordSeparator) {
            link.username + ":" + link.password
        } else {
            link.username
        }
        name = link.fragment

        link.queryParameter("mport")?.also {
            hopPortsToSingboxList(it)
            require(authorityPorts == null || hopPortsToSingboxList(authorityPorts) == hopPortsToSingboxList(it)) {
                "Conflicting Hysteria2 port ranges"
            }
            serverPorts = it
        }
        link.queryParameter("sni")?.also {
            sni = it
        }
        readShareInsecure(link)?.let { allowInsecure = it }
        // Recognize the speed extension without silently dropping it.
        // Nonzero values continue to require SN Link for export.
        link.shareNonNegativeInt("upmbps")?.let { uploadMbps = it }
        link.shareNonNegativeInt("downmbps")?.let { downloadMbps = it }
        // Hysteria2 pinSHA256 hashes the entire certificate, not its public key.
        // The currently pinned sing-box core supports only SPKI pinning.
        require(link.queryParameterValues("pinSHA256").none { !it.isNullOrBlank() }) {
            "Hysteria2 certificate pinSHA256 is not supported by this core; use a trusted certificate or an explicit public-key pin"
        }
        val publicKeyPins = link.queryParameterValues("certificate_public_key_sha256").filterNotNull()
        if (publicKeyPins.isNotEmpty()) {
            require(publicKeyPins.all { pin ->
                runCatching { Base64Codec.decode(pin).size == 32 }.getOrDefault(false)
            }) { "Invalid Hysteria2 public-key SHA-256 pin" }
            quicTlsOptions = org.json.JSONObject().put("certificate_public_key_sha256", org.json.JSONArray(publicKeyPins)).toString()
        }
        val kind = link.queryParameter("obfs").orEmpty().lowercase(java.util.Locale.ROOT)
        val secret = link.queryParameter("obfs-password").orEmpty()
        require(kind in setOf("", "none", "salamander", "gecko") &&
            (kind !in setOf("salamander", "gecko") || secret.isNotEmpty()) &&
            (kind != "none" || secret.isEmpty())) { "Invalid Hysteria2 obfuscation" }
        if (kind in setOf("salamander", "gecko")) hy2ObfsType = kind
        obfuscation = secret
        fun packetSize(key: String): String = link.queryParameter(key)?.let {
            val size = it.toIntOrNull() ?: error("Invalid Gecko packet size")
            require(size > 0) { "Invalid Gecko packet size" }
            size.toString()
        }.orEmpty()
        hy2GeckoMin = packetSize("minPacketSize")
        hy2GeckoMax = packetSize("maxPacketSize")
        require((hy2GeckoMin.isBlank() && hy2GeckoMax.isBlank()) ||
            (hy2ObfsType == "gecko" && !obfuscation.isNullOrBlank())) { "Packet size requires Gecko obfuscation" }
        require(hy2GeckoMin.isBlank() || hy2GeckoMax.isBlank() ||
            hy2GeckoMin.toInt() <= hy2GeckoMax.toInt()) { "Invalid Gecko packet range" }
    }
}

fun HysteriaBean.toUri(): String {
    var un = ""
    var pw = ""
    if (protocolVersion == 2) {
        if (authPayload.contains(":") && !authPayload.endsWith(":")) {
            un = authPayload.substringBefore(":")
            pw = authPayload.substringAfter(":")
        } else {
            un = authPayload
        }
    }
    //
    val builder = linkBuilder()
        .host(serverAddress)
        .port(getFirstPort(serverPorts))
        .username(un)
        .password(pw)
    if (serverPorts.trim().toIntOrNull() == null) {
        builder.addQueryParameter("mport", serverPorts)
    }
    if (name.isNotBlank()) {
        builder.encodedFragment(name.urlSafe())
    }
    if (allowInsecure) {
        builder.addQueryParameter("insecure", "1")
    }
    if (protocolVersion == 1) {
        if (sni.isNotBlank()) {
            builder.addQueryParameter("peer", sni)
        }
        if (authPayload.isNotBlank()) {
            builder.addQueryParameter("auth", authPayload)
        }
        builder.addQueryParameter("upmbps", "$uploadMbps")
        builder.addQueryParameter("downmbps", "$downloadMbps")
        if (alpn.isNotBlank()) {
            builder.addQueryParameter("alpn", alpn)
        }
        if (obfuscation.isNotBlank()) {
            builder.addQueryParameter("obfs", "xplus")
            builder.addQueryParameter("obfsParam", obfuscation)
        }
        when (protocol) {
            HysteriaBean.PROTOCOL_FAKETCP -> {
                builder.addQueryParameter("protocol", "faketcp")
            }

            HysteriaBean.PROTOCOL_WECHAT_VIDEO -> {
                builder.addQueryParameter("protocol", "wechat-video")
            }
        }
    } else {
        if (sni.isNotBlank()) {
            builder.addQueryParameter("sni", sni)
        }
        org.json.JSONObject(quicTlsOptions.ifBlank { "{}" }).optJSONArray("certificate_public_key_sha256")?.let { pins ->
            for (index in 0 until pins.length())
                builder.addQueryParameter("certificate_public_key_sha256", pins.getString(index))
        }
        if (obfuscation.isNotBlank()) {
            builder.addQueryParameter("obfs", hy2ObfsType)
            builder.addQueryParameter("obfs-password", obfuscation)
            if (hy2ObfsType == "gecko") {
                if (hy2GeckoMin.isNotBlank()) builder.addQueryParameter("minPacketSize", hy2GeckoMin)
                if (hy2GeckoMax.isNotBlank()) builder.addQueryParameter("maxPacketSize", hy2GeckoMax)
            }
        }
    }
    return builder.toLink(if (protocolVersion == 2) "hy2" else "hysteria")
}

/** Standard links contain connection essentials, not all client-specific options.
 * Offer the universal profile link instead when a standard link would lose settings. */
internal fun HysteriaBean.canShareStandardLink(): Boolean {
    if (caText.isNotBlank() || outboundDialer.isNotBlank() ||
        customOutboundJson.isNotBlank() || customConfigJson.isNotBlank() || hopInterval != 10) return false
    val tls = runCatching { JSONObject(quicTlsOptions.ifBlank { "{}" }) }.getOrNull() ?: return false
    if (runCatching { hopPortsToSingboxList(serverPorts) }.isFailure) return false
    if (protocolVersion == 1) {
        return uploadMbps >= 0 && downloadMbps >= 0 &&
            protocol in setOf(HysteriaBean.PROTOCOL_UDP, HysteriaBean.PROTOCOL_FAKETCP, HysteriaBean.PROTOCOL_WECHAT_VIDEO) &&
            authPayloadType != HysteriaBean.TYPE_BASE64 && streamReceiveWindow == 0 &&
            connectionReceiveWindow == 0 && !disableMtuDiscovery && tls.length() == 0
    }
    if (tls.keys().asSequence().any { it != "certificate_public_key_sha256" }) return false
    val geckoRepresentable = if (hy2GeckoMin.isBlank() && hy2GeckoMax.isBlank()) true else {
        val min = hy2GeckoMin.toIntOrNull()
        val max = hy2GeckoMax.toIntOrNull()
        hy2ObfsType == "gecko" && obfuscation.isNotBlank() &&
            (hy2GeckoMin.isBlank() || min != null && min > 0) &&
            (hy2GeckoMax.isBlank() || max != null && max > 0) &&
            (min == null || max == null || min <= max)
    }
    return geckoRepresentable && (obfuscation.isBlank() || hy2ObfsType in setOf("salamander", "gecko")) &&
        uploadMbps == 0 && downloadMbps == 0 &&
        listOf(hy2BbrProfile, hy2HopIntervalMax, hy2Network,
            hy2IdleTimeout, hy2KeepAlive, hy2StreamWindow, hy2ConnectionWindow, hy2MaxStreams,
            hy2InitialPacket, hy2Realm).all { it.isBlank() } &&
        !hy2BrutalDebug && !hy2DisableChrome && !hy2DisablePathMtu
}

fun JSONObject.parseHysteria1Json(): HysteriaBean {
    // TODO parse HY2 JSON+YAML
    return HysteriaBean().apply {
        protocolVersion = 1
        serverAddress = optString("server").substringBeforeLast(":")
        serverPorts = optString("server").substringAfterLast(":")
        uploadMbps = getIntNya("up_mbps")
        downloadMbps = getIntNya("down_mbps")
        obfuscation = getStr("obfs")
        getStr("auth")?.also {
            authPayloadType = HysteriaBean.TYPE_BASE64
            authPayload = it
        }
        getStr("auth_str")?.also {
            authPayloadType = HysteriaBean.TYPE_STRING
            authPayload = it
        }
        getStr("protocol")?.also {
            when (it) {
                "faketcp" -> {
                    protocol = HysteriaBean.PROTOCOL_FAKETCP
                }

                "wechat-video" -> {
                    protocol = HysteriaBean.PROTOCOL_WECHAT_VIDEO
                }
            }
        }
        sni = getStr("server_name")
        alpn = getStr("alpn")
        allowInsecure = getBool("insecure")

        streamReceiveWindow = getIntNya("recv_window_conn")
        connectionReceiveWindow = getIntNya("recv_window")
        disableMtuDiscovery = getBool("disable_mtu_discovery")
    }
}

fun HysteriaBean.buildHysteria1Config(port: Int, cacheFile: (() -> File)?): String {
    if (protocolVersion != 1) {
        throw Exception("error version: $protocolVersion")
    }
    return JSONObject().apply {
        put("server", displayAddress())
        when (protocol) {
            HysteriaBean.PROTOCOL_FAKETCP -> {
                put("protocol", "faketcp")
            }

            HysteriaBean.PROTOCOL_WECHAT_VIDEO -> {
                put("protocol", "wechat-video")
            }
        }
        put("up_mbps", uploadMbps)
        put("down_mbps", downloadMbps)
        put(
            "socks5", JSONObject(
                mapOf(
                    "listen" to "$LOCALHOST:$port",
                )
            )
        )
        put("retry", 5)
        put("fast_open", true)
        put("lazy_start", true)
        put("obfs", obfuscation)
        when (authPayloadType) {
            HysteriaBean.TYPE_BASE64 -> put("auth", authPayload)
            HysteriaBean.TYPE_STRING -> put("auth_str", authPayload)
        }
        if (sni.isBlank() && finalAddress == LOCALHOST && !serverAddress.isIpAddress()) {
            sni = serverAddress
        }
        if (sni.isNotBlank()) {
            put("server_name", sni)
        }
        if (alpn.isNotBlank()) put("alpn", alpn)
        if (caText.isNotBlank() && cacheFile != null) {
            val caFile = cacheFile()
            caFile.writeText(caText)
            put("ca", caFile.absolutePath)
        }

        if (allowInsecure) put("insecure", true)
        if (streamReceiveWindow > 0) put("recv_window_conn", streamReceiveWindow)
        if (connectionReceiveWindow > 0) put("recv_window", connectionReceiveWindow)
        if (disableMtuDiscovery) put("disable_mtu_discovery", true)

        put("hop_interval", hopInterval)
    }.toStringPretty()
}

fun isMultiPort(hyAddr: String): Boolean {
    if (!hyAddr.contains(":")) return false
    val p = hyAddr.substringAfterLast(":")
    if (p.contains("-") || p.contains(",")) return true
    return false
}

fun getFirstPort(portStr: String): Int {
    return portStr.substringBefore(",").substringBefore(":").substringBefore("-").trim().toIntOrNull() ?: 443
}

fun HysteriaBean.canUseSingBox(): Boolean {
    if (protocolVersion == 1 && protocol != HysteriaBean.PROTOCOL_UDP) return false
    return true
}

fun buildSingBoxOutboundHysteriaBean(bean: HysteriaBean, strictTls: Boolean = false): SingBoxOptions.SingBoxOption {
    return when (bean.protocolVersion) {
        1 -> SingBoxOptions.Outbound_HysteriaOptions().apply {
            type = "hysteria"
            server = bean.serverAddress
            com.niefigger.hub.fmt.v2ray.applyClientDialer(bean.outboundDialer, "", _hack_config_map)
            val port = bean.serverPorts.trim().toIntOrNull()
            require(port == null || port in 1..65535) { "Invalid server port" }
            if (port != null) {
                server_port = port
            } else {
                server_ports = hopPortsToSingboxList(bean.serverPorts)
            }
            hop_interval = "${bean.hopInterval}s"
            up_mbps = bean.uploadMbps
            down_mbps = bean.downloadMbps
            obfs = bean.obfuscation
            _hack_config_map.putAll(hysteria1QuicOptions(
                bean.streamReceiveWindow, bean.connectionReceiveWindow, bean.disableMtuDiscovery
            ))
            when (bean.authPayloadType) {
                HysteriaBean.TYPE_BASE64 -> auth = bean.authPayload
                HysteriaBean.TYPE_STRING -> auth_str = bean.authPayload
            }
            tls = SingBoxOptions.OutboundTLSOptions().apply {
                if (bean.sni.isNotBlank()) {
                    server_name = bean.sni
                }
                if (bean.alpn.isNotBlank()) {
                    alpn = bean.alpn.listByLineOrComma()
                }
                if (bean.caText.isNotBlank()) {
                    certificate = bean.caText
                }
                insecure = !strictTls && (bean.allowInsecure || DataStore.globalAllowInsecure)
                enabled = true
                com.niefigger.hub.fmt.applyQuicTlsOptions(bean.quicTlsOptions, _hack_config_map)
            }
        }

        2 -> SingBoxOptions.Outbound_Hysteria2Options().apply {
            type = "hysteria2"
            server = bean.serverAddress
            com.niefigger.hub.fmt.v2ray.applyClientDialer(bean.outboundDialer, "", _hack_config_map)
            val port = bean.serverPorts.trim().toIntOrNull()
            require(port == null || port in 1..65535) { "Invalid server port" }
            if (port != null) {
                server_port = port
            } else {
                server_ports = hopPortsToSingboxList(bean.serverPorts)
            }
            hop_interval = "${bean.hopInterval}s"
            up_mbps = bean.uploadMbps
            down_mbps = bean.downloadMbps
            if (bean.obfuscation.isNotBlank()) {
                val kind = bean.hy2ObfsType.ifBlank { "salamander" }
                require(kind in listOf("salamander", "gecko")) { "Invalid Hysteria2 obfuscation type" }
                val options = mutableMapOf<String, Any>("type" to kind, "password" to bean.obfuscation)
                if (kind == "gecko") {
                    fun packetSize(value: String): Int? = value.takeIf { it.isNotBlank() }?.let {
                        (it.toIntOrNull() ?: error("Invalid Gecko packet size")).also { n -> require(n > 0) }
                    }
                    val min = packetSize(bean.hy2GeckoMin)
                    val max = packetSize(bean.hy2GeckoMax)
                    require(min == null || max == null || min <= max) { "Invalid Gecko packet range" }
                    min?.let { options["min_packet_size"] = it }
                    max?.let { options["max_packet_size"] = it }
                }
                _hack_config_map["obfs"] = options
            }
//            disable_mtu_discovery = bean.disableMtuDiscovery
            bean.hy2BbrProfile.takeIf { it.isNotBlank() }?.let {
                require(it in listOf("standard", "conservative", "aggressive")) { "Invalid BBR profile" }
                _hack_config_map["bbr_profile"] = it
            }
            bean.hy2HopIntervalMax.takeIf { it.isNotBlank() }?.let { _hack_config_map["hop_interval_max"] = it }
            bean.hy2Network.trim().takeIf { it.isNotEmpty() }?.let {
                require(it in listOf("tcp", "udp")) { "Invalid Hysteria2 network" }
                _hack_config_map["network"] = it
            }
            bean.hy2IdleTimeout.trim().takeIf { it.isNotEmpty() }?.let { _hack_config_map["idle_timeout"] = it }
            bean.hy2KeepAlive.trim().takeIf { it.isNotEmpty() }?.let { _hack_config_map["keep_alive_period"] = it }
            bean.hy2StreamWindow.trim().takeIf { it.isNotEmpty() }?.let { _hack_config_map["stream_receive_window"] = it }
            bean.hy2ConnectionWindow.trim().takeIf { it.isNotEmpty() }?.let { _hack_config_map["connection_receive_window"] = it }
            bean.hy2MaxStreams.trim().takeIf { it.isNotEmpty() }?.let {
                val value = it.toIntOrNull() ?: error("Invalid max_concurrent_streams")
                require(value > 0) { "max_concurrent_streams must be positive" }
                _hack_config_map["max_concurrent_streams"] = value
            }
            bean.hy2InitialPacket.trim().takeIf { it.isNotEmpty() }?.let {
                val value = it.toIntOrNull() ?: error("Invalid initial_packet_size")
                require(value > 0) { "initial_packet_size must be positive" }
                _hack_config_map["initial_packet_size"] = value
            }
            if (bean.hy2BrutalDebug) _hack_config_map["brutal_debug"] = true
            if (bean.hy2DisableChrome) _hack_config_map["disable_chrome_parrot"] = true
            if (bean.hy2DisablePathMtu) _hack_config_map["disable_path_mtu_discovery"] = true
            bean.hy2Realm.trim().takeIf { it.isNotEmpty() }?.let {
                val realm = com.google.gson.JsonParser.parseString(it).asJsonObject
                require(realm.has("server_url") && realm.has("realm_id") && realm.has("stun_servers")) { "Realm requires server_url, realm_id and stun_servers" }
                _hack_config_map["realm"] = realm
            }
            password = bean.authPayload
//            if (bean.streamReceiveWindow > 0) {
//                recv_window_conn = bean.streamReceiveWindow.toLong()
//            }
//            if (bean.connectionReceiveWindow > 0) {
//                recv_window_conn = bean.connectionReceiveWindow.toLong()
//            }
            tls = SingBoxOptions.OutboundTLSOptions().apply {
                if (bean.sni.isNotBlank()) {
                    server_name = bean.sni
                }
                alpn = listOf("h3")
                if (bean.caText.isNotBlank()) {
                    certificate = bean.caText
                }
                insecure = !strictTls && (bean.allowInsecure || DataStore.globalAllowInsecure)
                enabled = true
                com.niefigger.hub.fmt.applyQuicTlsOptions(bean.quicTlsOptions, _hack_config_map)
            }
        }

        else -> error("error_version $bean.protocolVersion")
    }
}

fun hopPortsToSingboxList(s: String): List<String> {
    return s.split(",").map { entry ->
        val parts = entry.trim().replace("-", ":").split(":")
        require(parts.size in 1..2) { "Invalid port range" }
        val first = parts.first().trim().toIntOrNull() ?: error("Invalid port")
        val last = parts.last().trim().toIntOrNull() ?: error("Invalid port")
        require(first in 1..65535 && last in first..65535) { "Invalid port range" }
        "$first:$last"
    }
}
