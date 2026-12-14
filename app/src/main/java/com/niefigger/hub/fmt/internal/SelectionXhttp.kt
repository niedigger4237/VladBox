package com.niefigger.hub.fmt.internal

import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.v2ray.XhttpExtra
import org.json.JSONObject

/** One TLS endpoint and one duplex HTTP/2 request. No alternate resolver or download dialer. */
internal object SelectionXhttp {
    private fun extra(options: JSONObject) {
        if (listOf("downloadSettings", "download_settings", "download").any(options::has))
            DefinitionProblem.XHTTP_DOWNLOAD.reject()
        if (options.length() != 0) DefinitionProblem.XHTTP_EXTRA.reject()
    }

    private fun mode(value: String, reality: Boolean) {
        if (value != "stream-one" && !(reality && value == "auto")) DefinitionProblem.XHTTP_MODE.reject()
        require(XhttpExtra.resolveMode(value, reality, false) == "stream-one")
    }

    fun source(stream: JSONObject) {
        val fields = listOf("xhttpSettings", "splithttpSettings").filter(stream::has)
        if (fields.size > 1) DefinitionProblem.XHTTP_EXTRA.reject()
        val settings = fields.singleOrNull()?.let { stream.getJSONObject(it) } ?: JSONObject()
        if (settings.has("extra")) extra(settings.optJSONObject("extra") ?: DefinitionProblem.XHTTP_EXTRA.reject())
        extra(XhttpExtra.extractTransportExtra(settings))
        mode(if (settings.has("mode")) settings.text("mode") else "auto", stream.opt("security") == "reality")
    }

    fun physical(bean: StandardV2RayBean) {
        if (bean !is VMessBean || !bean.isVLESS) DefinitionProblem.UNSUPPORTED_TRANSPORT.reject()
        if (bean.vlessNetwork !in setOf("", "tcp", "udp")) DefinitionProblem.XHTTP_NETWORK.reject()
        if (bean.security != "tls" || bean.sni.isBlank() || bean.alpn !in setOf("", "h2") ||
            bean.tlsMaxVersion == "1.2" && bean.tlsMinVersion == "1.3" ||
            bean.realityPubKey.isNotEmpty() && (bean.tlsMaxVersion == "1.2" || bean.utlsFingerprint.isBlank()))
            DefinitionProblem.XHTTP_TLS.reject()
        mode(bean.xhttpMode, bean.realityPubKey.isNotEmpty())
        if (bean.xhttpExtra.isNotBlank()) {
            AutoSelectValidator.checkJson(bean.xhttpExtra)
            extra(JSONObject(bean.xhttpExtra))
        }
        if (bean.path.isNotEmpty() && (!bean.path.startsWith("/") || bean.path.startsWith("//") ||
                bean.path.any { it !in '!'..'~' || it in "#%?\\" })) DefinitionProblem.XHTTP_EXTRA.reject()
        if (bean.transportHeaders.isNotBlank()) DefinitionProblem.XHTTP_EXTRA.reject()
    }
}
