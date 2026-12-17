package com.niefigger.hub.fmt.v2ray

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.trojan.TrojanBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.util.encoding.Base64Codec
import org.json.JSONArray
import org.json.JSONObject

/** Portable standalone Xray client profile. Not a translation of app-wide routing,
 * group chains, DNS settings or Android-specific rule-set files. */
internal object XrayJsonExport {
    enum class Format { MODERN, LEGACY }

    fun supports(bean: AbstractBean, format: Format): Boolean =
        supports(bean) && (format == Format.MODERN || (bean !is HysteriaBean &&
            !(bean is StandardV2RayBean && bean.security == "tls" &&
                bean.realityPubKey.isNotBlank() && bean.realityMldsa65Verify.isNotBlank())))

    private val transports = setOf("tcp", "xhttp", "ws", "grpc", "httpupgrade")
    fun supports(bean: AbstractBean): Boolean = when (bean) {
        is VMessBean, is TrojanBean -> (bean as StandardV2RayBean).type in transports
        is HttpBean -> bean.type == "tcp"
        is SOCKSBean -> bean.protocol == SOCKSBean.PROTOCOL_SOCKS5
        is ShadowsocksBean -> true
        is WireGuardBean -> !bean.isAmnezia && bean.wgTransport.orEmpty() in setOf("", "udp")
        is HysteriaBean -> bean.protocolVersion == 2
        else -> false
    }

    private val xhttpKeys = setOf("headers", "xPaddingBytes", "noGRPCHeader", "noSSEHeader",
        "scMaxEachPostBytes", "scMinPostsIntervalMs", "scMaxBufferedPosts", "scStreamUpServerSecs",
        "serverMaxHeaderBytes", "xmux", "xPaddingObfsMode", "xPaddingKey", "xPaddingHeader",
        "xPaddingPlacement", "xPaddingMethod", "uplinkHTTPMethod", "sessionIDPlacement",
        "sessionIDKey", "sessionIDTable", "sessionIDLength", "seqPlacement", "seqKey",
        "uplinkDataPlacement", "uplinkDataKey", "uplinkChunkSize", "downloadSettings")
    private fun requireKeys(obj: JSONObject, allowed: Set<String>, scope: String) {
        val unsupported = obj.keys().asSequence().filter { it !in allowed }.toList()
        require(unsupported.isEmpty()) { "Unsupported Xray export $scope: " + unsupported.joinToString() }
    }

    private fun validateExtra(extra: JSONObject, download: Boolean = false) {
        requireKeys(extra, xhttpKeys + if (download) setOf("host", "path", "mode") else emptySet(), "XHTTP")
        extra.optJSONObject("xmux")?.let {
            requireKeys(it, setOf("maxConcurrency", "maxConnections", "cMaxReuseTimes",
                "hMaxRequestTimes", "hMaxReusableSecs", "hKeepAlivePeriod"), "XMUX")
        }
        if (extra.has("downloadSettings") && !extra.isNull("downloadSettings")) {
            require(!download) { "Nested XHTTP download is unsupported" }
            val stream = extra.getJSONObject("downloadSettings")
            requireKeys(stream, setOf("address", "port", "network", "method", "security",
                "xhttpSettings", "splithttpSettings", "tlsSettings", "realitySettings"), "download stream")
            val settings = stream.optJSONObject("xhttpSettings") ?: stream.optJSONObject("splithttpSettings")
            settings?.let {
                val nested = it.optJSONObject("extra")
                if (nested != null) {
                    requireKeys(it, setOf("host", "path", "mode", "extra"), "download XHTTP")
                    validateExtra(nested, true)
                } else validateExtra(it, true)
            }
            stream.optJSONObject("realitySettings")?.let {
                requireKeys(it, setOf("serverName", "fingerprint", "password", "publicKey", "shortId",
                    "mldsa65Verify", "spiderX", "show"), "download REALITY")
                // toShareExtra also accepts legacy links. Normalize their key
                // alias to the same modern schema as the primary outbound.
                // The legacy template converts both streams back to publicKey.
                if (stream.optString("security") == "reality") {
                    val password = it.optString("password")
                    val publicKey = it.optString("publicKey")
                    require(password.isEmpty() || publicKey.isEmpty() || password == publicKey) {
                        "Conflicting XHTTP download REALITY keys"
                    }
                    val key = password.ifBlank { publicKey }
                    require(key.isNotBlank()) { "Missing XHTTP download REALITY key" }
                    it.remove("publicKey")
                    it.put("password", key)
                }
            }
            stream.optJSONObject("tlsSettings")?.let {
                requireKeys(it, setOf("serverName", "fingerprint", "alpn", "minVersion", "maxVersion",
                    "disableSNI", "allowInsecure"), "download TLS")
                require(!it.optBoolean("allowInsecure") && !it.optBoolean("disableSNI")) {
                    "Insecure TLS or disabled SNI is not supported by portable Xray export"
                }
                it.remove("disableSNI")
            }
        }
    }

    fun build(bean: AbstractBean, format: Format = Format.MODERN): JSONObject {
        require(supports(bean, format)) { "Profile protocol or transport has no portable Xray export" }
        require(bean.serverAddress.isNotBlank() && bean.customOutboundJson.isBlank() && bean.customConfigJson.isBlank()) {
            "Invalid endpoint or custom sing-box overrides"
        }
        if (bean !is HysteriaBean) require(bean.serverPort in 1..65535) { "Invalid server port" }
        if (bean !is StandardV2RayBean) return XrayExportTemplates.render(simpleOutbound(bean), bean.displayName(), format)
        require(bean.outboundDialer.isBlank() && !bean.enableMux && bean.packetEncoding == 0 &&
            bean.vlessNetwork.isBlank()) { "Profile has sing-box-specific dialer, mux or packet encoding" }
        require(!bean.enableECH && bean.echConfig.isBlank() && bean.echConfigPath.isBlank() &&
            !bean.tlsFragment && !bean.tlsRecordFragment && !bean.tlsKernelTx && !bean.tlsKernelRx &&
            bean.tlsSpoof.isBlank() && bean.tlsEngine.isBlank() && bean.certificates.isBlank() &&
            bean.tlsPubKeySha256.isBlank() && bean.tlsCertificatePath.isBlank() &&
            bean.tlsClientCertificate.isBlank() && bean.tlsClientKey.isBlank() &&
            bean.tlsClientCertificatePath.isBlank() && bean.tlsClientKeyPath.isBlank() &&
            bean.tlsHandshakeTimeout.isBlank() && !bean.tlsDisableSni && !bean.allowInsecure) {
            "Profile has TLS or transport options without a portable Xray mapping"
        }
        val reality = bean.realityPubKey.isNotBlank()
        require(bean.security in setOf("none", "tls") && (!reality || bean.security == "tls")) {
            "Unsupported Xray security"
        }
        val settings = endpoint(bean)
        val protocol = when (bean) {
            is VMessBean -> {
                require(bean.uuid.isNotBlank()) { "Missing user ID" }
                settings.put("id", bean.uuid)
                if (bean.isVLESS) {
                    settings.put("encryption", bean.vlessEncryption.ifBlank { "none" })
                    if (bean.encryption.isNotBlank() && bean.encryption !in setOf("none", "auto")) {
                        require(bean.encryption == "xtls-rprx-vision" && bean.type == "tcp") { "Unsupported VLESS flow/transport" }
                        settings.put("flow", bean.encryption)
                    }
                    "vless"
                } else {
                    require(bean.alterId == 0 && !bean.globalPadding && !bean.authenticatedLength) {
                        "Unsupported VMess legacy authentication or extensions"
                    }
                    require(bean.encryption in setOf("", "auto", "aes-128-gcm", "chacha20-poly1305")) {
                        "Unsupported VMess security"
                    }
                    settings.put("security", bean.encryption.ifBlank { "auto" })
                    "vmess"
                }
            }
            is TrojanBean -> {
                require(bean.password.isNotBlank()) { "Missing Trojan password" }
                settings.put("password", bean.password)
                "trojan"
            }
            is HttpBean -> {
                require(!reality && bean.httpPath.isBlank() && bean.httpHeaders.isBlank()) {
                    "Unsupported HTTP proxy path, headers or REALITY"
                }
                credentials(settings, bean.username, bean.password)
                "http"
            }
            else -> error("Unsupported Xray protocol")
        }
        val stream = JSONObject().put("network", if (bean.type == "tcp") "raw" else bean.type)
            .put("security", if (reality) "reality" else bean.security)
        if (reality) {
            require(bean.type in setOf("tcp", "xhttp", "grpc")) { "REALITY transport unsupported by Xray" }
            require(bean.effectiveRealityHybridMode() == "auto") {
                "Explicit X25519MLKEM768 mode has no portable Xray setting"
            }
            require(bean.alpn.isBlank() && !bean.tlsDisableSni && bean.tlsMinVersion.isBlank() &&
                bean.tlsMaxVersion.isBlank() && bean.tlsCipherSuites.isBlank() && bean.tlsCurves.isBlank()) {
                "Unsupported REALITY TLS overrides"
            }
            stream.put("realitySettings", JSONObject().put("serverName", bean.sni)
                .put("fingerprint", bean.utlsFingerprint.ifBlank { "chrome" })
                .put("password", bean.realityPubKey).put("shortId", bean.realityShortId).apply {
                    validateRealityMldsa65(bean.realityMldsa65Verify).takeIf { it.isNotBlank() }
                        ?.let { put("mldsa65Verify", it) }
                })
        } else if (bean.security == "tls") {
            stream.put("tlsSettings", JSONObject().apply {
                if (bean.sni.isNotBlank()) put("serverName", bean.sni)
                if (bean.utlsFingerprint.isNotBlank()) put("fingerprint", bean.utlsFingerprint)
                if (bean.alpn.isNotBlank()) put("alpn", JSONArray(bean.alpn.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }))
                if (bean.tlsMinVersion.isNotBlank()) put("minVersion", bean.tlsMinVersion)
                if (bean.tlsMaxVersion.isNotBlank()) put("maxVersion", bean.tlsMaxVersion)
                if (bean.tlsCipherSuites.isNotBlank()) put("cipherSuites", values(bean.tlsCipherSuites).joinToString(":"))
                if (bean.tlsCurves.isNotBlank()) put("curvePreferences", JSONArray(bean.tlsCurves.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }))
            })
        }
        require(bean.transportHeaders.isBlank() || bean.type in setOf("ws", "httpupgrade")) {
            "Transport headers have no equivalent for this transport"
        }
        if (bean.type in setOf("ws", "httpupgrade")) {
            require(bean.wsMaxEarlyData == 0 && bean.earlyDataHeaderName.isBlank()) {
                "WebSocket early data requires manual Xray conversion"
            }
            require(bean.path.substringAfter('?', "").split('&').none { it.substringBefore('=') == "ed" }) {
                "Xray interprets ed in the transport path as early data"
            }
            val transport = JSONObject().put("path", bean.path.ifBlank { "/" })
            if (bean.host.isNotBlank()) transport.put("host", bean.host)
            if (bean.transportHeaders.isNotBlank()) {
                val headers = JSONObject()
                for (line in bean.transportHeaders.lines().filter { it.isNotBlank() }) {
                    val colon = line.indexOf(':')
                    require(colon > 0) { "Invalid transport header" }
                    val key = line.substring(0, colon).trim()
                    require(key.isNotBlank() && !key.equals("Host", true) &&
                        headers.keys().asSequence().none { it.equals(key, true) }) { "Duplicate or unsupported Host header" }
                    headers.put(key, line.substring(colon + 1).trim())
                }
                transport.put("headers", headers)
            }
            stream.put(if (bean.type == "ws") "wsSettings" else "httpupgradeSettings", transport)
        }
        if (bean.type == "grpc") {
            stream.put("grpcSettings", JSONObject().put("serviceName", bean.path).apply {
                if (bean.grpcAuthority.isNotEmpty()) put("authority", checkedGrpcAuthority(bean.grpcAuthority))
                if (bean.grpcIdleTimeout > 0) put("idle_timeout", bean.grpcIdleTimeout)
                if (bean.grpcPingTimeout > 0) put("health_check_timeout", bean.grpcPingTimeout)
                if (bean.grpcPermitWithoutStream) put("permit_without_stream", true)
            })
        }
        if (bean.type == "xhttp") {
            val normalized = XhttpExtra.toSingBox(bean.xhttpExtra, bean.xhttpMode, reality)
            val xhttp = JSONObject().put("path", bean.path.ifBlank { "/" })
                .put("mode", XhttpExtra.resolveMode(bean.xhttpMode, reality, normalized.containsKey("download")))
            if (bean.host.isNotBlank()) xhttp.put("host", bean.host)
            val extra = XhttpExtra.toShareExtra(bean.xhttpExtra, bean.xhttpMode, reality)
            if (extra.isNotBlank()) {
                val options = JSONObject(extra)
                validateExtra(options)
                xhttp.put("extra", options)
            }
            stream.put("xhttpSettings", xhttp)
        }
        return XrayExportTemplates.render(JSONObject().put("tag", "proxy").put("protocol", protocol)
            .put("settings", settings).put("streamSettings", stream), bean.displayName(), format)
    }

    private fun endpoint(bean: AbstractBean) = JSONObject().put("address", bean.serverAddress).put("port", bean.serverPort)

    private fun credentials(settings: JSONObject, user: String, pass: String) {
        require(user.isNotBlank() || pass.isEmpty()) { "Password requires a username" }
        if (user.isNotEmpty()) settings.put("user", user).put("pass", pass)
    }

    private fun values(text: String): List<String> =
        text.split(',', '\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }

    private fun prefix(address: String): String =
        if ('/' in address) address else address + if (':' in address) "/128" else "/32"

    private fun simpleOutbound(bean: AbstractBean): JSONObject {
        val settings = endpoint(bean)
        var stream: JSONObject? = null
        val protocol = when (bean) {
            is SOCKSBean -> {
                require(bean.protocol == SOCKSBean.PROTOCOL_SOCKS5 && !bean.sUoT &&
                    bean.outboundNetwork.isBlank() && bean.outboundDialer.isBlank()) { "Unsupported SOCKS options" }
                credentials(settings, bean.username, bean.password)
                "socks"
            }
            is ShadowsocksBean -> {
                require(bean.plugin.isBlank() && !bean.sUoT && !bean.enableMux &&
                    bean.outboundNetwork.isBlank() && bean.outboundDialer.isBlank()) { "Unsupported Shadowsocks plugin, UoT, mux or dialer" }
                require(bean.method in setOf("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305",
                    "chacha20-poly1305", "xchacha20-ietf-poly1305", "xchacha20-poly1305",
                    "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305") &&
                    bean.password.isNotBlank()) { "Unsupported Shadowsocks cipher or missing password" }
                settings.put("method", bean.method).put("password", bean.password)
                "shadowsocks"
            }
            is WireGuardBean -> {
                require(bean.wgTransport.orEmpty() in setOf("", "udp") && !bean.isAmnezia && !bean.system && bean.workers == 0 && bean.udpTimeout.isBlank() &&
                    bean.wgInterfaceName.isBlank() && bean.wgListenPort == 0 && bean.wgUdpMapping.isBlank() &&
                    bean.wgUdpFiltering.isBlank() && bean.wgUdpNatMax == 0 && bean.wgBuffers == 0 &&
                    !bean.wgDisablePauses && bean.wgExtraPeers.isBlank() && bean.wgDialer.isBlank()) {
                    "Unsupported WireGuard endpoint or AmneziaWG options"
                }
                require(bean.mtu != 0) { "Automatic WireGuard MTU has no portable Xray mapping; set an explicit MTU or use SN Link" }
                require(bean.privateKey.isNotBlank() && bean.peerPublicKey.isNotBlank() &&
                    bean.mtu > 0 && bean.persistentKeepalive >= 0) { "Invalid WireGuard profile" }
                val addresses = values(bean.localAddress).map(::prefix)
                val allowed = values(bean.wgAllowedIps).map(::prefix)
                require(addresses.isNotEmpty() && allowed.isNotEmpty()) { "WireGuard addresses and Allowed IPs required" }
                val host = bean.serverAddress.removePrefix("[").removeSuffix("]")
                val peer = JSONObject().put("publicKey", XrayJsonImport.wireguardKey(bean.peerPublicKey))
                    .put("endpoint", (if (':' in host) "[$host]" else host) + ":" + bean.serverPort)
                    .put("keepAlive", bean.persistentKeepalive).put("allowedIPs", JSONArray(allowed))
                if (bean.peerPreSharedKey.isNotBlank()) peer.put("preSharedKey", XrayJsonImport.wireguardKey(bean.peerPreSharedKey))
                settings.remove("address")
                settings.remove("port")
                settings.put("secretKey", XrayJsonImport.wireguardKey(bean.privateKey)).put("address", JSONArray(addresses))
                    .put("peers", JSONArray().put(peer)).put("mtu", bean.mtu).put("noKernelTun", true)
                if (bean.reserved.isNotBlank()) {
                    val raw = bean.reserved.trim()
                    val nums = values(raw.removePrefix("[").removeSuffix("]")).map { it.toIntOrNull() }
                    val bytes = if (nums.size == 3 && nums.all { it != null && it in 0..255 })
                        nums.map { it!! } else Base64Codec.decode(raw).map { it.toInt() and 255 }
                    require(bytes.size == 3) { "WireGuard reserved must contain three bytes" }
                    settings.put("reserved", JSONArray(bytes))
                }
                "wireguard"
            }
            is HysteriaBean -> {
                val port = bean.serverPorts.trim().toIntOrNull()
                require(bean.protocolVersion == 2 && port != null && port in 1..65535 &&
                    bean.authPayload.isNotBlank()) { "Hysteria2 single port and authentication required" }
                require(!bean.allowInsecure && bean.caText.isBlank() && bean.outboundDialer.isBlank() &&
                    bean.quicTlsOptions.isBlank() && bean.uploadMbps == 0 && bean.downloadMbps == 0 &&
                    bean.streamReceiveWindow == 0 && bean.connectionReceiveWindow == 0 && !bean.disableMtuDiscovery &&
                    listOf(bean.hy2BbrProfile, bean.hy2HopIntervalMax, bean.hy2GeckoMin, bean.hy2GeckoMax,
                        bean.hy2Network, bean.hy2IdleTimeout, bean.hy2KeepAlive, bean.hy2StreamWindow,
                        bean.hy2ConnectionWindow, bean.hy2MaxStreams, bean.hy2InitialPacket, bean.hy2Realm).all { it.isBlank() } &&
                    !bean.hy2BrutalDebug && !bean.hy2DisableChrome && !bean.hy2DisablePathMtu) {
                    "Advanced Hysteria2 settings require manual Xray conversion"
                }
                settings.put("version", 2).put("port", port)
                stream = JSONObject().put("network", "hysteria").put("security", "tls")
                    .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", bean.authPayload))
                    .put("tlsSettings", JSONObject().apply {
                        if (bean.sni.isNotBlank()) put("serverName", bean.sni)
                        put("alpn", JSONArray(listOf("h3")))
                    })
                if (bean.obfuscation.isNotBlank()) {
                    require(bean.hy2ObfsType == "salamander") { "Unsupported Hysteria2 obfuscation" }
                    requireNotNull(stream).put("finalmask", JSONObject().put("udp", JSONArray().put(
                        JSONObject().put("type", "salamander").put("settings", JSONObject().put("password", bean.obfuscation)))))
                }
                "hysteria"
            }
            else -> error("Unsupported Xray protocol")
        }
        return JSONObject().put("tag", "proxy").put("protocol", protocol).put("settings", settings).apply {
            stream?.let { put("streamSettings", it) }
        }
    }

    fun export(bean: AbstractBean, format: Format = Format.MODERN): Pair<String, String> =
        build(bean, format).toString(2) to (bean.displayName() + "-xray-" +
            format.name.lowercase() + ".json")
}
