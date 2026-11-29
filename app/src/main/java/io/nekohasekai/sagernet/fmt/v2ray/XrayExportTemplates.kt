package io.nekohasekai.sagernet.fmt.v2ray

import org.json.JSONArray
import org.json.JSONObject

/** Standalone templates adapted from v2rayNG's v2ray_config.json and the
 * Xray-core v25.3.6 / current main outbound schemas. No Android paths,
 * direct fallback, example credentials or app-wide DNS/routing policies.
 * Parse a fresh template per export; never mutate a shared JSON object. */
internal object XrayExportTemplates {
    private const val CLIENT = """
        {
          "remarks": "",
          "log": {"loglevel":"warning"},
          "inbounds":[
            {"tag":"socks-in","listen":"127.0.0.1","port":10808,"protocol":"socks","settings":{"auth":"noauth","udp":true}},
            {"tag":"http-in","listen":"127.0.0.1","port":10809,"protocol":"http","settings":{}}
          ],
          "outbounds":[],
          "routing":{"domainStrategy":"AsIs","rules":[]}
        }
    """
    private const val MODERN = """{"tag":"proxy","protocol":"","settings":{}}"""
    private const val LEGACY_VNEXT = """{"tag":"proxy","protocol":"","settings":{"vnext":[{"address":"","port":0,"users":[{}]}]}}"""
    private const val LEGACY_SERVERS = """{"tag":"proxy","protocol":"","settings":{"servers":[{"address":"","port":0}]}}"""

    private val legacyXhttp = setOf("headers", "xPaddingBytes", "noGRPCHeader",
        "noSSEHeader", "scMaxEachPostBytes", "scMinPostsIntervalMs", "scMaxBufferedPosts",
        "scStreamUpServerSecs", "xmux", "downloadSettings")

    private fun copyFields(from: JSONObject, to: JSONObject, except: Set<String> = emptySet()) {
        for (key in from.keys()) if (key !in except) to.put(key, from.get(key))
    }

    /** Legacy targets the checked v25.3.6 schema, not arbitrary old cores.
     * Refuse newer security/transport features rather than silently dropping them. */
    private fun legacyStream(stream: JSONObject) {
        if (stream.optString("network") == "raw") stream.put("network", "tcp")
        require(!stream.has("finalmask") && !stream.has("hysteriaSettings")) {
            "Hysteria2/FinalMask requires Modern Xray JSON"
        }
        stream.optJSONObject("realitySettings")?.let {
            require(!it.has("mldsa65Verify")) { "ML-DSA-65 REALITY requires Modern Xray JSON" }
            if (it.has("password")) {
                it.put("publicKey", it.get("password"))
                it.remove("password")
            }
        }
        val xhttp = stream.optJSONObject("xhttpSettings") ?: stream.optJSONObject("splithttpSettings")
        xhttp?.let {
            val options = it.optJSONObject("extra") ?: it
            val supported = legacyXhttp + setOf("host", "path", "mode")
            require(options.keys().asSequence().all { key -> key in supported }) {
                "Advanced XHTTP options require Modern Xray JSON"
            }
            options.optJSONObject("downloadSettings")?.let(::legacyStream)
        }
    }

    fun render(proxy: JSONObject, name: String, format: XrayJsonExport.Format): JSONObject {
        val protocol = proxy.getString("protocol")
        val fields = proxy.getJSONObject("settings")
        val legacy = format == XrayJsonExport.Format.LEGACY
        val template = when {
            !legacy || protocol == "wireguard" -> MODERN
            protocol in setOf("vless", "vmess") -> LEGACY_VNEXT
            protocol in setOf("trojan", "shadowsocks", "http", "socks") -> LEGACY_SERVERS
            else -> error("Protocol requires Modern Xray JSON")
        }
        val outbound = JSONObject(template).put("protocol", protocol)
        val settings = outbound.getJSONObject("settings")
        when {
            !legacy || protocol == "wireguard" -> copyFields(fields, settings)
            protocol in setOf("vless", "vmess") -> {
                val server = settings.getJSONArray("vnext").getJSONObject(0)
                server.put("address", fields.get("address")).put("port", fields.get("port"))
                val user = server.getJSONArray("users").getJSONObject(0)
                copyFields(fields, user, setOf("address", "port"))
                if (protocol == "vmess") user.put("alterId", 0)
            }
            protocol in setOf("http", "socks") -> {
                val server = settings.getJSONArray("servers").getJSONObject(0)
                server.put("address", fields.get("address")).put("port", fields.get("port"))
                if (fields.has("user")) {
                    server.put("users", JSONArray().put(JSONObject()
                        .put("user", fields.get("user")).put("pass", fields.get("pass"))))
                }
            }
            else -> copyFields(fields, settings.getJSONArray("servers").getJSONObject(0))
        }
        proxy.optJSONObject("streamSettings")?.let {
            val stream = JSONObject(it.toString())
            if (legacy) legacyStream(stream)
            outbound.put("streamSettings", stream)
        }
        return JSONObject(CLIENT).put("remarks", name).put("outbounds", JSONArray().put(outbound))
    }
}
