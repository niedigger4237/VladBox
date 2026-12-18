package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.ProfileJsonNames
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.config.MasqueImport
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import com.niefigger.hub.fmt.hysteria.parseHysteria1Json
import com.niefigger.hub.fmt.shadowsocks.parseShadowsocks
import com.niefigger.hub.fmt.trojan_go.parseTrojanGo
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.util.json.toStringPretty
import com.niefigger.hub.util.serialization.applyDefaultValues
import org.json.JSONArray
import org.json.JSONObject

/** JSON profile parsing independent of subscription download and persistence. */
internal object SubscriptionJsonParser {
    /** A generic array is one response. Do not silently discard an unknown sibling. */
    fun parseSubscription(json: Any, fileName: String): List<AbstractBean> {
        if (json is JSONArray) return (0 until json.length()).flatMap { index ->
            parseSubscription(json.get(index), if (json.length() == 1) fileName else "")
                .also { require(it.isNotEmpty()) }
        }
        require(json is JSONObject)
        if (json.has("method") && !json.has("outbounds") && !json.has("type")) {
            // An HTTP error document may also contain a method field.
            require(listOf("server", "method", "password").all { (json.opt(it) as? String)?.isNotBlank() == true })
            require(json.optInt("server_port") in 1..65535)
        }
        return parseJSON(json, fileName)
    }

    fun parseJSON(json: Any, fileName: String = ""): List<AbstractBean> {
        AutoSelectAdmission.check(json)
        require(!com.niefigger.hub.fmt.v2ray.XrayBalancerPlan.hasDefinitions(json)) {
            com.niefigger.hub.database.ProxyEntity.AUTO_SELECT_NOT_READY
        }
        if (XrayJsonImport.recognizes(json)) return XrayJsonImport.parse(json, fileName)
        fun named(bean: AbstractBean, source: JSONObject): AbstractBean {
            bean.initializeDefaultValues()
            bean.name = ProfileJsonNames.metadata(source)
                ?: bean.name.takeIf { it.isNotBlank() }
                ?: ProfileJsonNames.fileName(fileName).orEmpty()
            return bean
        }
        fun outbound(node: JSONObject, container: JSONObject? = null, single: Boolean = true): AbstractBean {
            if (com.niefigger.hub.fmt.config.ProtonS13Profile.recognizes(node))
                return com.niefigger.hub.fmt.config.ProtonS13Profile.parse(node, ProfileJsonNames.importedName(node, container, fileName, single))
            if (ProtonTcpJson.isProton(node)) return ProtonTcpJson.parse(node, ProfileJsonNames.importedName(node, container, fileName, single))
            return ConfigBean().applyDefaultValues().apply {
                val normalized = MasqueImport.normalize(node)
                type = 1
                config = ProfileJsonNames.cleanOutbound(normalized).toStringPretty()
                name = ProfileJsonNames.importedName(node, container, fileName, single)
            }
        }
        if (json is JSONObject) {
            if (com.niefigger.hub.fmt.config.ProtonWarpProfile.recognizes(json)) {
                return listOf(com.niefigger.hub.fmt.config.ProtonWarpProfile.parse(json, fileName))
            }
            return when {
                json.has("outbounds") || json.has("endpoints") -> {
                    val nodes = ProfileJsonNames.proxies(json)
                    nodes.map { outbound(it, json, nodes.size == 1) }
                }
                com.niefigger.hub.fmt.config.ProtonS13Profile.recognizes(json) || ProtonTcpJson.isProton(json) || MasqueImport.isMasque(json) || ProfileJsonNames.isEndpoint(json) ||
                    (json.has("type") && json.has("server") && json.has("server_port")) ->
                    listOf(outbound(json))
                json.has("server") && !json.has("type") && !json.has("server_port") && (json.has("up") || json.has("up_mbps")) ->
                    listOf(named(json.parseHysteria1Json(), json))
                json.has("method") -> listOf(named(json.parseShadowsocks(), json))
                json.has("remote_addr") -> listOf(named(json.parseTrojanGo(), json))
                json.has("server") && json.has("server_port") -> listOf(outbound(json))
                else -> emptyList()
            }
        }
        if (json is JSONArray) {
            return (0 until json.length()).flatMap { i ->
                when (val item = json.opt(i)) {
                    is JSONObject, is JSONArray -> parseJSON(item, if (json.length() == 1) fileName else "")
                    else -> emptyList()
                }
            }
        }
        return emptyList()
    }
}
