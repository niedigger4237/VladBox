package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.AbstractBean
import org.json.JSONArray
import org.json.JSONObject

/** Portable standalone Xray client profile. Not a translation of app-wide routing,
 * group chains, DNS settings or Android-specific rule-set files. */
internal object XrayJsonExport {
    fun supports(bean: AbstractBean): Boolean =
        bean is VMessBean && bean.isVLESS && bean.type in setOf("tcp", "xhttp")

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
            }
            stream.optJSONObject("tlsSettings")?.let {
                requireKeys(it, setOf("serverName", "fingerprint", "alpn", "minVersion", "maxVersion",
                    "disableSNI", "allowInsecure"), "download TLS")
                require(!it.optBoolean("allowInsecure")) { "Insecure TLS is not supported by portable Xray export" }
            }
        }
    }

    fun build(bean: AbstractBean): JSONObject {
        require(supports(bean)) { "Xray export supports VLESS RAW/TCP and XHTTP profiles" }
        bean as VMessBean
        require(bean.serverAddress.isNotBlank() && bean.serverPort in 1..65535 && bean.uuid.isNotBlank()) {
            "Invalid VLESS endpoint"
        }
        require(bean.customOutboundJson.isBlank() && bean.customConfigJson.isBlank() &&
            bean.outboundDialer.isBlank() && !bean.enableMux && bean.packetEncoding == 0 &&
            bean.vlessNetwork.isBlank()) { "Profile has sing-box-specific overrides, dialer, mux or packet encoding" }
        require(!bean.enableECH && bean.echConfig.isBlank() && bean.echConfigPath.isBlank() &&
            !bean.tlsFragment && !bean.tlsRecordFragment && !bean.tlsKernelTx && !bean.tlsKernelRx &&
            bean.tlsSpoof.isBlank() && bean.tlsEngine.isBlank() && bean.certificates.isBlank() &&
            bean.tlsPubKeySha256.isBlank() && bean.tlsCertificatePath.isBlank() &&
            bean.tlsClientCertificate.isBlank() && bean.tlsClientKey.isBlank() &&
            bean.tlsClientCertificatePath.isBlank() && bean.tlsClientKeyPath.isBlank() &&
            bean.tlsHandshakeTimeout.isBlank() && bean.transportHeaders.isBlank() && !bean.allowInsecure) {
            "Profile has TLS or transport options without a portable Xray mapping"
        }
        val reality = bean.realityPubKey.isNotBlank()
        require(bean.security in setOf("none", "tls") && (!reality || bean.security == "tls")) {
            "Unsupported Xray security"
        }
        val settings = JSONObject().put("address", bean.serverAddress).put("port", bean.serverPort)
            .put("id", bean.uuid).put("encryption", bean.vlessEncryption.ifBlank { "none" })
        if (bean.encryption.isNotBlank() && bean.encryption !in setOf("none", "auto")) {
            require(bean.encryption == "xtls-rprx-vision") { "Unsupported VLESS flow" }
            settings.put("flow", bean.encryption)
        }
        val stream = JSONObject().put("network", if (bean.type == "tcp") "raw" else "xhttp")
            .put("security", if (reality) "reality" else bean.security)
        if (reality) {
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
                if (bean.tlsDisableSni) put("disableSNI", true)
                if (bean.tlsMinVersion.isNotBlank()) put("minVersion", bean.tlsMinVersion)
                if (bean.tlsMaxVersion.isNotBlank()) put("maxVersion", bean.tlsMaxVersion)
                if (bean.tlsCipherSuites.isNotBlank()) put("cipherSuites", bean.tlsCipherSuites.replace(',', ':'))
                if (bean.tlsCurves.isNotBlank()) put("curvePreferences", JSONArray(bean.tlsCurves.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }))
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
        fun inbound(protocol: String, port: Int): JSONObject = JSONObject().put("tag", protocol + "-in")
            .put("listen", "127.0.0.1").put("port", port).put("protocol", protocol)
            .put("settings", if (protocol == "socks") JSONObject().put("auth", "noauth").put("udp", true) else JSONObject())
        val proxy = JSONObject().put("tag", "proxy").put("protocol", "vless")
            .put("settings", settings).put("streamSettings", stream)
        return JSONObject().put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", JSONArray().put(inbound("socks", 10808)).put(inbound("http", 10809)))
            .put("outbounds", JSONArray().put(proxy))
    }

    fun export(bean: AbstractBean): Pair<String, String> =
        build(bean).toString(2) to (bean.displayName() + "-xray.json")
}
