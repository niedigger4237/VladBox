package com.niefigger.hub.fmt.shadowsocks

import com.niefigger.hub.ktx.*
import com.niefigger.hub.util.encoding.unUrlSafe
import com.niefigger.hub.util.encoding.urlSafe
import com.niefigger.hub.util.json.getIntNya
import com.niefigger.hub.util.json.getStr
import com.niefigger.hub.util.network.linkBuilder
import com.niefigger.hub.util.network.toLink
import com.niefigger.hub.SingBoxOptions
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

private fun String.decodeSsPayload(): String =
    Base64.getDecoder().decode(replace('-', '+').replace('_', '/')
        .filterNot { it.isWhitespace() }).toString(Charsets.UTF_8)

fun ShadowsocksBean.fixPluginName() {
    if (plugin.startsWith("simple-obfs")) {
        plugin = plugin.replaceFirst("simple-obfs", "obfs-local")
    }
}

fun parseShadowsocks(url: String): ShadowsocksBean {

    if (url.substringBefore("#").contains("@")) {
        var link = url.replace("ss://", "https://").toHttpUrlOrNull() ?: error(
            "Invalid Shadowsocks URI"
        )

        if (link.username.isBlank()) { // fix justmysocks's shit link
            link = (("https://" + url.substringAfter("ss://")
                .substringBefore("#")
                .decodeSsPayload()).toHttpUrlOrNull()
                ?: error("invalid jms link $url")
                    ).newBuilder().fragment(url.substringAfter("#")).build()
        }

        require(link.queryParameterValues("plugin").distinct().size <= 1) { "Conflicting Shadowsocks plugin parameters" }

        // SIP002: explicit user info (including Shadowsocks 2022).
        if (link.password.isNotEmpty()) {
            require(link.username.isNotBlank()) { "Missing Shadowsocks method" }
            return ShadowsocksBean().apply {
                serverAddress = link.host
                serverPort = link.port
                method = link.username
                password = link.password
                plugin = link.queryParameter("plugin") ?: ""
                name = link.fragment
                fixPluginName()
            }
        }

        val methodAndPswd = link.username.decodeSsPayload()
        require(':' in methodAndPswd && methodAndPswd.substringBefore(':').isNotBlank()) {
            "Invalid Shadowsocks Base64 credentials"
        }
        val methodName = methodAndPswd.substringBefore(':')
        require(methodAndPswd.substringAfter(':').isNotEmpty() || methodName == "none") {
            "Missing Shadowsocks password"
        }

        return ShadowsocksBean().apply {
            serverAddress = link.host
            serverPort = link.port
            method = methodAndPswd.substringBefore(":")
            password = methodAndPswd.substringAfter(":")
            plugin = link.queryParameter("plugin") ?: ""
            name = link.fragment
            fixPluginName()
        }
    } else {
        // v2rayN style
        var v2Url = url

        if (v2Url.contains("#")) v2Url = v2Url.substringBefore("#")

        // The legacy payload is raw method:password@host:port, not a
        // percent-encoded URL. Parse its endpoint separately from credentials.
        val decoded = v2Url.substringAfter("ss://").decodeSsPayload()
        require('@' in decoded) { "Missing Shadowsocks endpoint" }
        val credentials = decoded.substringBeforeLast('@')
        val endpoint = decoded.substringAfterLast('@')
        require(':' in credentials && credentials.substringBefore(':').isNotBlank()) {
            "Invalid Shadowsocks legacy credentials"
        }
        val methodName = credentials.substringBefore(':')
        val secret = credentials.substringAfter(':')
        require(secret.isNotEmpty() || methodName == "none") { "Missing Shadowsocks password" }
        val link = ("https://" + endpoint).toHttpUrlOrNull() ?: error("Invalid Shadowsocks legacy endpoint")
        require(link.encodedPath == "/" && link.query == null && link.fragment == null &&
            link.username.isEmpty() && link.password.isEmpty()) { "Invalid Shadowsocks legacy endpoint" }

        return ShadowsocksBean().apply {
            serverAddress = link.host
            serverPort = link.port
            method = methodName
            password = secret
            plugin = ""
            val remarks = url.substringAfter("#", "").unUrlSafe()
            if (remarks.isNotBlank()) name = remarks
        }
    }

}

fun ShadowsocksBean.toUri(): String {

    val builder = linkBuilder()
        .host(serverAddress)
        .port(serverPort)

    if (method.startsWith("2022-")) builder.username(method).password(password)
    else builder.username(Base64.getUrlEncoder().withoutPadding().encodeToString("$method:$password".toByteArray(Charsets.UTF_8)))

    if (plugin.isNotBlank()) {
        builder.addQueryParameter("plugin", plugin)
    }

    if (name.isNotBlank()) {
        builder.encodedFragment(name.urlSafe())
    }

    val link = builder.toLink("ss")
    // SIP002 permits omitting the empty path, but only remove that slash.
    val end = link.indexOf('/', "ss://".length)
    return if (end >= 0) link.removeRange(end, end + 1) else link

}

fun JSONObject.parseShadowsocks(): ShadowsocksBean {
    return ShadowsocksBean().apply {
        serverAddress = getStr("server")
        serverPort = getIntNya("server_port")
        password = getStr("password")
        method = getStr("method")
        name = optString("remarks", "")

        val pId = getStr("plugin")
        if (!pId.isNullOrBlank()) {
            plugin = pId + ";" + optString("plugin_opts", "")
        }
    }
}

fun buildSingBoxOutboundShadowsocksBean(bean: ShadowsocksBean): SingBoxOptions.Outbound_ShadowsocksOptions {
    return SingBoxOptions.Outbound_ShadowsocksOptions().apply {
        type = "shadowsocks"
        com.niefigger.hub.fmt.v2ray.applyClientDialer(bean.outboundDialer, bean.outboundNetwork, _hack_config_map)
        server = bean.serverAddress
        server_port = bean.serverPort
        password = bean.password
        method = bean.method
        require(!bean.enableMux || !bean.sUoT) { "Shadowsocks multiplex conflicts with UDP over TCP" }
        if (bean.plugin.isNotBlank()) {
            plugin = bean.plugin.substringBefore(";")
            plugin_opts = bean.plugin.substringAfter(";", "")
            if (plugin == "none") {
                plugin = null
                plugin_opts = null
            }
        }
    }
}
