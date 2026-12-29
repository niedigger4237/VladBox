package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.WarpConfExporter
import org.json.JSONArray
import org.json.JSONObject

/** Exports node fragments, not a complete client configuration. */
internal object MasqueExporter {
    enum class Format { NF_CORE, MIHOMO, XRAY }
    enum class Http { H3, H2, AUTO }
    // Pinned NF Core M5 Cloudflare.DefaultEndpointH2V4; editable because
    // live availability and the peer certificate are not guaranteed.
    const val DEFAULT_NF_H2_ADDRESS = "162.159.198.2"
    const val DEFAULT_SNI = "www.microsoft.com"
    data class Settings(val format: Format = Format.NF_CORE, val http: Http = Http.H2,
                        val http2Address: String = DEFAULT_NF_H2_ADDRESS,
                        val http2Port: String = "443",
                        val sni: String = DEFAULT_SNI,
                        // Primary H3 or non-NF endpoint. Empty keeps the registered peer.
                        val primary: String = "")

    val availableFormats = listOf(Format.NF_CORE, Format.MIHOMO, Format.XRAY)

    fun allowedHttp(format: Format): List<Http> =
        if (format == Format.NF_CORE) Http.entries else listOf(Http.H3, Http.H2)

    fun validate(settings: Settings) {
        require(settings.http in allowedHttp(settings.format)) { "Unsupported MASQUE transport for selected client" }
        if (settings.primary.isNotEmpty() && (settings.format != Format.NF_CORE || settings.http != Http.H2)) {
            val endpoint = MasqueEdge.parse(settings.primary)
            if (settings.http == Http.H2) endpoint.checkTcp()
        }
        val labels = settings.sni.split('.')
        require(settings.sni.length in 1..253 && labels.size >= 2 &&
            labels.all { it.length in 1..63 && it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?")) } &&
            labels.last().any { it in 'a'..'z' || it in 'A'..'Z' }) {
            "Invalid MASQUE TLS server name"
        }
        if (settings.format == Format.NF_CORE && settings.http != Http.H3) {
            require(!settings.http2Address.contains('/')) { "Invalid HTTP/2 endpoint address" }
            val address = WarpAccountValidation.ipv4(settings.http2Address)
            MasqueEdge(address, 443).checkTcp()
            require(!address.startsWith("169.254.")) { "Invalid HTTP/2 endpoint address" }
            require(settings.http2Port.matches(Regex("[0-9]{1,5}")) &&
                settings.http2Port.toInt() in 1..65535) { "Invalid HTTP/2 endpoint port" }
        }
    }

    fun render(account: MasqueAccount, settings: Settings): WarpConfExporter.Output {
        validate(settings)
        val primary = if (settings.primary.isEmpty() || settings.format == Format.NF_CORE && settings.http == Http.H2)
            MasqueEdge(account.server, account.port) else MasqueEdge.parse(settings.primary)
        if (settings.http == Http.H2 && settings.format != Format.NF_CORE) primary.checkTcp()
        val http = settings.http.name.lowercase(java.util.Locale.ROOT)
        val v4 = account.ipv4.takeIf { it.isNotEmpty() }?.let { cidr(it, 32) }
        val v6 = account.ipv6.takeIf { it.isNotEmpty() }?.let { cidr(it, 128) }
        val addresses = listOfNotNull(v4, v6)
        require(addresses.isNotEmpty())
        val label = "warp-masque-$http"
        return when (settings.format) {
            Format.NF_CORE -> {
                val h2 = settings.http == Http.H2
                val auto = settings.http == Http.AUTO
                val credentials = JSONObject().put("private_key", account.privateKeyDer)
                    .put("public_key", account.serverPublicKeyDer)
                v4?.let { credentials.put("ipv4", it) }
                v6?.let { credentials.put("ipv6", it) }
                val node = JSONObject().put("type", "masque").put("tag", label)
                    .put("system", false).put("use_http2", h2)
                    .put("address", if (h2) settings.http2Address else primary.ip)
                    .put("port", if (h2) settings.http2Port.toInt() else primary.port)
                    .put("credentials", credentials)
                    .put("tls", JSONObject().put("server_name", settings.sni)
                        .put("insecure", false))
                if (auto) node.put("auto_http2", true)
                    .put("http2_address", settings.http2Address)
                    .put("http2_port", settings.http2Port.toInt())
                WarpConfExporter.Output("$label-nf-core.json", node.toString(2), account.privateKeyDer)
            }
            Format.MIHOMO -> {
                // Android JSONObject.quote can escape '/' as '\/'. Some YAML
                // readers reject that JSON-specific escape; use literal slashes.
                fun q(s: String) = yamlScalar(s)
                val yaml = buildString {
                    appendLine("proxies:")
                    appendLine("  - name: ${q(label)}")
                    appendLine("    type: masque")
                    appendLine("    server: ${q(primary.ip)}")
                    appendLine("    port: ${primary.port}")
                    appendLine("    private-key: ${q(account.privateKeyDer)}")
                    appendLine("    public-key: ${q(account.serverPublicKeyDer)}")
                    v4?.let { appendLine("    ip: ${q(it)}") }
                    v6?.let { appendLine("    ipv6: ${q(it)}") }
                    appendLine("    mtu: 1280")
                    appendLine("    udp: true")
                    appendLine("    sni: ${q(settings.sni)}")
                    appendLine("    network: ${if (settings.http == Http.H2) "h2" else "quic"}")
                }
                WarpConfExporter.Output("$label-mihomo.yaml", yaml, account.privateKeyDer)
            }
            Format.XRAY -> {
                val warp = JSONObject().put("privateKey", account.privateKeyDer)
                    .put("publicKey", account.serverPublicKeyDer)
                    .put("address", JSONArray(addresses))
                val stream = JSONObject().put("method", "masque").put("security", "tls")
                    .put("masqueSettings", JSONObject().put("warp", warp))
                    .put("tlsSettings", JSONObject()
                        .put("serverName", settings.sni)
                        .put("alpn", JSONArray(listOf(http))))
                val node = JSONObject().put("protocol", "masque").put("tag", label)
                    .put("settings", JSONObject().put("address", primary.ip).put("port", primary.port))
                    .put("streamSettings", stream)
                WarpConfExporter.Output("$label-xray.json", node.toString(2), account.privateKeyDer)
            }
        }
    }

    internal fun yamlScalar(value: String): String =
        JSONObject.quote(value).replace("\\/", "/")

    private fun cidr(value: String, bits: Int): String =
        value.substringBefore('/') + "/$bits"
}
