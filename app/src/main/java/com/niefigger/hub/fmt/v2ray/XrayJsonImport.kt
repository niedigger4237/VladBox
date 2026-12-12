package com.niefigger.hub.fmt.v2ray

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.ProxyChainTransportPolicy
import com.niefigger.hub.fmt.describeChainTransport
import com.niefigger.hub.fmt.trojan.TrojanBean
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.fmt.v2ray.XrayJsonImport.ImportedChain
import org.json.JSONArray
import org.json.JSONObject

/**
 * Imports Xray client outbounds into editable managed profiles, not an Xray
 * runtime. Inbounds, DNS and route policy are intentionally managed by the app.
 * Never flatten a proxy chain or silently downgrade authentication.
 */
object XrayJsonImport {
    fun recognizes(value: Any?): Boolean = when (value) {
        is JSONObject -> (value.optString("protocol").isNotBlank() && !value.has("type") &&
            !value.has("server") && !value.has("remote_addr")) ||
            (value.optJSONArray("outbounds")?.let { a -> (0 until a.length()).any { recognizes(a.opt(it)) } } == true)
        is JSONArray -> (0 until value.length()).any { recognizes(value.opt(it)) }
        else -> false
    }

    /** Hop order is physical ingress to exit, matching ChainBean.proxies. */
    data class ImportedChain(val name: String, val hops: List<AbstractBean>,
                             val source: com.niefigger.hub.fmt.internal.ChainBean? = null)

    private val profiles = XrayReader(strict = false)
    private val members = XrayReader(strict = true)

    fun parse(value: Any, fileName: String = "", onChains: ((List<ImportedChain>) -> Unit)? = null) =
        profiles.parse(value, fileName, onChains)

    internal fun wireguardKey(value: String) = profiles.wireguardKey(value)

    internal fun parseMember(value: JSONObject): AbstractBean = members.parse(value).single()
}

/** Persisted members must reject even inactive unknown options. Ordinary imports retain their compatibility rules. */
private class XrayReader(private val strict: Boolean) {
    private val originalProtocols = setOf("vless", "vmess", "trojan")
    private val supported = originalProtocols + setOf("http", "socks", "shadowsocks", "wireguard", "hysteria")
    private val helpers = setOf("freedom", "blackhole", "dns")

    private fun objects(array: JSONArray): List<JSONObject> =
        (0 until array.length()).map { array.getJSONObject(it) }

    private fun obj(value: JSONObject, key: String): JSONObject =
        if (value.has(key) && !value.isNull(key)) value.getJSONObject(key) else JSONObject()

    private fun active(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL, false -> false
        is Number -> value.toDouble() != 0.0
        is String -> value.isNotEmpty()
        is JSONObject -> value.keys().asSequence().any { active(value.opt(it)) }
        is JSONArray -> value.length() != 0
        else -> true
    }

    private fun checkKeys(value: JSONObject, allowed: Set<String>, context: String) {
        val unsupported = value.keys().asSequence().filter { it !in allowed && (strict || active(value.opt(it))) }.toList()
        if (strict && unsupported.isNotEmpty()) throw XrayMemberField(unsupported.first())
        require(unsupported.isEmpty()) { "Unsupported Xray $context: " + unsupported.joinToString() }
    }

    // Display metadata is independent of the raw outbound tag used for chains.
    private fun displayName(value: JSONObject): String =
        listOf("remarks", "name").firstNotNullOfOrNull { key ->
            (value.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()

    private fun meaningfulTag(value: JSONObject): String =
        value.optString("tag").trim().takeUnless {
            it.matches(Regex("(?i)^(?:proxy|outbound|vless|vmess|trojan|http|socks|shadowsocks|wireguard|hysteria)(?:[-_ ]?\\d+)?$"))
        }.orEmpty()

    // Account values are not interchangeable: JSONObject.optString/optInt
    // would otherwise coerce malformed credentials or replace an invalid alterId.
    private fun accountString(value: JSONObject, key: String, fallback: String = ""): String {
        if (!value.has(key) || value.isNull(key)) return fallback
        return value.opt(key) as? String ?: throw IllegalArgumentException("Invalid Xray $key")
    }

    private fun requiredAccountString(value: JSONObject, key: String): String =
        accountString(value, key).takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing Xray $key")

    private fun accountAlterId(value: JSONObject): Int {
        if (!value.has("alterId") || value.isNull("alterId")) return 0
        val raw = value.opt("alterId")
        return raw?.toString()?.toIntOrNull()?.takeIf { it >= 0 }
            ?: throw IllegalArgumentException("Invalid Xray alterId")
    }

    private fun dependency(outbound: JSONObject): String {
        val legacy = obj(outbound, "proxySettings")
        val sock = obj(obj(outbound, "streamSettings"), "sockopt")
        val tag = accountString(legacy, "tag")
        val dialer = accountString(sock, "dialerProxy")
        checkKeys(legacy, setOf("tag", "transportLayer"), "proxySettings")
        val transportLayer = transportBoolean(legacy, "transportLayer")
        require(!active(legacy) || (tag.isNotBlank() && transportLayer)) {
            "Legacy Xray proxySettings requires transportLayer=true for equivalent conversion"
        }
        require(tag.isBlank() || dialer.isBlank()) { "Conflicting Xray proxySettings and dialerProxy" }
        return dialer.ifBlank { tag }
    }

    fun parse(value: Any, fileName: String = "", onChains: ((List<ImportedChain>) -> Unit)? = null): List<AbstractBean> {
        require(!XrayBalancerPlan.hasDefinitions(value)) { "Explicit Xray balancers require Auto Select import" }
        val outbounds = when (value) {
            is JSONObject -> if (value.has("outbounds")) objects(value.getJSONArray("outbounds")) else listOf(value)
            is JSONArray -> {
                val entries = objects(value)
                if (entries.all { it.has("protocol") }) entries
                else {
                    val chains = mutableListOf<ImportedChain>()
                    val beans = entries.flatMap { parse(it, fileName, if (onChains == null) null else { c -> chains.addAll(c); Unit }) }
                    if (chains.isNotEmpty()) onChains?.invoke(chains)
                    return beans
                }
            }
            else -> throw IllegalArgumentException("Expected Xray JSON object")
        }
        val configName = (value as? JSONObject)?.takeIf { it.has("outbounds") }?.let(::displayName).orEmpty()
        val sourceName = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
            .replace(Regex("(?i)\\.json$"), "")
        val proxies = outbounds.filter { it.optString("protocol") !in helpers }
        require(proxies.isNotEmpty()) { "No supported Xray client outbounds" }
        val tagged = linkedMapOf<String, JSONObject>()
        for (outbound in outbounds) {
            val tag = accountString(outbound, "tag")
            if (tag.isNotBlank()) require(tagged.put(tag, outbound) == null) { "Duplicate Xray outbound tag: $tag" }
            if (outbound.optString("protocol") in helpers) {
                require(dependency(outbound).isBlank()) { "Chained Xray helper outbound is unsupported" }
            }
        }
        val dependencies = proxies.map { dependency(it) }
        require(dependencies.none { it.isNotBlank() } || onChains != null) {
            "Xray chains must be imported from a file or clipboard; subscription chains are not supported yet"
        }
        // Validate every dependency before creating any profiles.
        val byTag = proxies.mapIndexedNotNull { i, outbound ->
            outbound.optString("tag").takeIf { it.isNotBlank() }?.let { it to i }
        }.toMap()
        fun hopOrder(index: Int, seen: Set<Int> = emptySet()): List<Int> {
            require(index !in seen) { "Circular Xray proxy chain" }
            require(seen.size < 32) { "Xray proxy chain exceeds 32 hops" }
            val dep = dependencies[index]
            if (dep.isBlank()) return listOf(index)
            val previous = byTag[dep] ?: throw IllegalArgumentException("Missing or unsupported Xray chain hop: $dep")
            return hopOrder(previous, seen + index) + index
        }
        val orders = proxies.indices.map { hopOrder(it) }
        val beans = proxies.mapIndexed { index, outbound ->
            val protocol = outbound.optString("protocol")
            require(protocol in supported) { "Unsupported Xray outbound protocol: $protocol" }
            val stream = obj(outbound, "streamSettings")
            // The validated dependency is represented by ChainBean, not a raw tag.
            val sock = obj(stream, "sockopt")
            if (dependencies[index].isNotBlank() && active(sock.opt("tcpFastOpen"))) {
                throw IllegalArgumentException("Xray chained tcpFastOpen has no equivalent on an inner dialer")
            }
            require(!transportBoolean(obj(outbound, "mux"), "enabled")) { "Xray Mux.Cool is not equivalent to sing-box multiplex" }
            checkKeys(outbound, setOf("protocol", "tag", "settings", "streamSettings", "mux", "proxySettings", "remarks", "name"), "outbound")
            val settings = outbound.getJSONObject("settings")
            val tagName = meaningfulTag(outbound)
            val parentName = configName.ifBlank { sourceName }
            fun assignName(bean: AbstractBean) {
                val endpointName = "${protocol.uppercase(java.util.Locale.ROOT)} — ${bean.serverAddress}"
                bean.name = displayName(outbound).ifBlank {
                    if (parentName.isNotBlank()) {
                        if (proxies.size == 1) parentName
                        else "$parentName — ${tagName.ifBlank { endpointName }}"
                    } else tagName.ifBlank { endpointName }
                }
            }
            val localStream = JSONObject(stream.toString())
            localStream.optJSONObject("sockopt")?.remove("dialerProxy")
            if (protocol !in originalProtocols) {
                // The dependency is represented by ChainBean for native
                // additional outbounds/endpoints as well.
                val bean = readAdditional(protocol, settings, localStream)
                assignName(bean)
                bean.initializeDefaultValues()
                return@mapIndexed bean
            }
            val arrayKey = if (protocol == "trojan") "servers" else "vnext"
            val flat = settings.has("address")
            val server = if (flat) {
                require(!active(settings.opt(arrayKey))) { "Ambiguous Xray server settings" }
                settings
            } else {
                checkKeys(settings, setOf(arrayKey), "settings")
                val entries = objects(settings.getJSONArray(arrayKey))
                require(entries.size == 1) { "Multiple endpoints require explicit Xray balancing conversion" }
                entries.single()
            }
            val user = if (flat || protocol == "trojan") server else {
                checkKeys(server, setOf("address", "port", "users"), "server")
                val users = objects(server.getJSONArray("users"))
                require(users.size == 1) { "Multiple users require explicit Xray balancing conversion" }
                users.single()
            }
            val accountKeys = when (protocol) {
                "vless" -> setOf("id", "flow", "encryption", "alterId")
                "vmess" -> setOf("id", "security", "alterId")
                else -> setOf("password")
            } + setOf("level", "email") + if (user === server) setOf("address", "port") else emptySet()
            checkKeys(user, accountKeys, "$protocol account")
            val address = requiredAccountString(server, "address")
            val port = checkedPort(server)
            val bean: StandardV2RayBean = if (protocol == "trojan") {
                TrojanBean().apply { password = requiredAccountString(user, "password") }
            } else {
                VMessBean().apply {
                    uuid = requiredAccountString(user, "id")
                    val importedAlterId = accountAlterId(user)
                    alterId = if (protocol == "vless") -1 else importedAlterId
                    if (protocol == "vless") {
                        require(importedAlterId == 0) { "Unexpected VLESS alterId" }
                        val flow = accountString(user, "flow")
                        // The managed sing-box flow cannot preserve the Xray UDP/443 override.
                        require(flow in setOf("", "xtls-rprx-vision")) { "Unsupported VLESS flow" }
                        encryption = flow
                        vlessEncryption = accountString(user, "encryption", "none")
                    } else encryption = accountString(user, "security", "auto")
                }
            }
            bean.serverAddress = address
            bean.serverPort = port
            assignName(bean)
            bean.initializeDefaultValues()
            readStream(bean, localStream)
            bean.initializeDefaultValues()
            if (bean.type == "xhttp") {
                val extra = XhttpExtra.toSingBox(bean.xhttpExtra, bean.xhttpMode, bean.realityPubKey.isNotBlank())
                val download = extra["download"] as? Map<*, *>
                require(download?.get("detour") == null) { "Independent XHTTP download detour requires explicit conversion" }
            }
            bean
        }
        // Same physical ingress -> exit policy as ConfigBuilder. Imported
        // Hysteria profiles are restricted to native Hysteria2 options.
        for (order in orders) if (order.size > 1) {
            ProxyChainTransportPolicy.validate(order.map { i ->
                describeChainTransport(beans[i], beans[i].name)
            })
        }
        val chainNames = mutableSetOf<String>()
        val chains = orders.mapIndexedNotNull { index, order ->
            if (order.size < 2) null else {
                val name = beans[index].name + " (Chain)"
                var unique = name
                var suffix = 2
                while (!chainNames.add(unique)) unique = "$name (${suffix++})"
                ImportedChain(unique, order.map { beans[it] })
            }
        }
        if (chains.isNotEmpty()) {
            // Label inner components explicitly: selecting them individually omits their chain.
            for (i in orders.indices) if (orders[i].size > 1) beans[i].name += " (Chain hop)"
            onChains?.invoke(chains)
        }
        return beans
    }

    private fun checkedPort(value: JSONObject, key: String = "port"): Int {
        val port = value.opt(key)?.toString()?.toIntOrNull()
        require(port != null && port in 1..65535) { "Invalid Xray $key" }
        return port
    }

    private fun singleServer(settings: JSONObject): JSONObject {
        if (settings.has("address")) {
            require(!active(settings.opt("servers"))) { "Ambiguous Xray server settings" }
            return settings
        }
        checkKeys(settings, setOf("servers"), "settings")
        val servers = objects(settings.getJSONArray("servers"))
        require(servers.size == 1) { "Multiple Xray endpoints require explicit balancing conversion" }
        return servers.single()
    }

    private fun credentials(server: JSONObject): Pair<String, String> {
        val users = server.optJSONArray("users")
        require(!server.has("users") || server.isNull("users") || users != null) { "Invalid Xray users" }
        val account = if (users != null && users.length() > 0) {
            require(users.length() == 1 && !active(server.opt("user")) && !active(server.opt("pass"))) {
                "Multiple or ambiguous Xray proxy credentials"
            }
            users.getJSONObject(0).also { checkKeys(it, setOf("user", "pass", "level", "email"), "proxy account") }
        } else server
        val user = accountString(account, "user")
        val pass = accountString(account, "pass")
        require(user.isNotBlank() || pass.isEmpty()) { "Xray password requires a username" }
        return user to pass
    }

    private fun plainStream(stream: JSONObject) {
        checkKeys(stream, setOf("network", "method", "security", "sockopt"), "plain proxy stream")
        val network = accountString(stream, "network")
        val method = accountString(stream, "method")
        require(network in setOf("tcp", "raw", "") && method in setOf("tcp", "raw", "") &&
            accountString(stream, "security", "none") in setOf("none", "")) { "Unsupported Xray proxy transport or TLS" }
        checkKeys(obj(stream, "sockopt"), setOf("domainStrategy", "happyEyeballs"), "plain proxy socket")
    }

    internal fun wireguardKey(value: String): String {
        val bytes = runCatching { Base64Codec.decode(value) }.getOrNull()
            ?: runCatching { Base64Codec.decodeUrl(value) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid Xray WireGuard key encoding")
        require(bytes.size == 32) { "Xray WireGuard keys must contain 32 bytes" }
        return Base64Codec.encode(bytes)
    }

    private fun boundedInt(value: JSONObject, key: String, fallback: Int, min: Int, max: Int): Int {
        if (!value.has(key) || value.isNull(key)) return fallback
        val number = value.opt(key)?.toString()?.toIntOrNull()
        require(number != null && number in min..max) { "Invalid Xray $key" }
        return number
    }

    private fun wireguardAddresses(value: JSONObject, key: String): String {
        val addresses = XrayTlsImport.list(value, key)
        require(addresses.isNotEmpty()) { "Missing or empty Xray WireGuard $key" }
        for (address in addresses) {
            val parts = address.split('/')
            require(parts.size in 1..2) { "Invalid Xray WireGuard $key" }
            val ip = parts[0]
            // Check numeric literals only; never resolve a hostname during import.
            val ipv6 = ':' in ip
            val valid = if (ipv6) {
                ip.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' } &&
                    runCatching { java.net.InetAddress.getByName(ip) }.isSuccess
            } else {
                val octets = ip.split('.')
                octets.size == 4 && octets.all { part ->
                    part.isNotEmpty() && part.all { it in '0'..'9' } &&
                        (part.toIntOrNull()?.let { it in 0..255 } == true)
                }
            }
            require(valid) { "Invalid Xray WireGuard $key address" }
            if (parts.size == 2) {
                val prefix = parts[1].toIntOrNull()
                require(prefix != null && prefix in 0..(if (ipv6) 128 else 32)) { "Invalid Xray WireGuard $key prefix" }
            }
        }
        return addresses.joinToString(",")
    }

    private fun readAdditional(protocol: String, settings: JSONObject, stream: JSONObject): AbstractBean {
        if (protocol == "wireguard") {
            plainStream(stream)
            checkKeys(settings, setOf("secretKey", "address", "peers", "mtu", "reserved", "noKernelTun", "workers", "domainStrategy"), "WireGuard")
            // Kernel mode and worker tuning are local implementation settings.
            boundedInt(settings, "workers", 0, 0, Int.MAX_VALUE)
            transportBoolean(settings, "noKernelTun")
            val peers = objects(settings.getJSONArray("peers"))
            require(peers.size == 1) { "Multiple WireGuard peers require explicit conversion" }
            val peer = peers.single()
            checkKeys(peer, setOf("publicKey", "preSharedKey", "endpoint", "keepAlive", "allowedIPs"), "WireGuard peer")
            val endpoint = requiredAccountString(peer, "endpoint")
            val rawHost = endpoint.substringBeforeLast(':', "")
            val host = rawHost.removePrefix("[").removeSuffix("]")
            val port = endpoint.substringAfterLast(':', "").toIntOrNull()
            require(host.isNotBlank() && host.none { it.isWhitespace() || it in "[]/" } &&
                (if (':' in host) rawHost == "[$host]" else rawHost == host) &&
                port != null && port in 1..65535) { "Invalid Xray WireGuard endpoint" }
            val local = wireguardAddresses(settings, "address")
            val allowed = if (peer.has("allowedIPs") && !peer.isNull("allowedIPs"))
                wireguardAddresses(peer, "allowedIPs") else "0.0.0.0/0,::/0"
            val reservedBytes = when (val raw = settings.opt("reserved")) {
                null, JSONObject.NULL -> emptyList()
                is JSONArray -> (0 until raw.length()).map {
                    raw.opt(it)?.toString()?.toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid Xray WireGuard reserved byte")
                }
                is String -> Base64Codec.decode(raw).map { it.toInt() and 255 }
                else -> throw IllegalArgumentException("Invalid Xray WireGuard reserved")
            }
            require((reservedBytes.isEmpty() || reservedBytes.size == 3) && reservedBytes.all { it in 0..255 }) {
                "Xray WireGuard reserved must be empty or three bytes"
            }
            return WireGuardBean().apply {
                serverAddress = host
                serverPort = port
                localAddress = local
                privateKey = wireguardKey(requiredAccountString(settings, "secretKey"))
                peerPublicKey = wireguardKey(requiredAccountString(peer, "publicKey"))
                peerPreSharedKey = accountString(peer, "preSharedKey").let { if (it.isBlank()) "" else wireguardKey(it) }
                wgAllowedIps = allowed
                mtu = boundedInt(settings, "mtu", 1420, 0, 65535).let { if (it == 0) 1420 else it }
                persistentKeepalive = boundedInt(peer, "keepAlive", 0, 0, 65535)
                reserved = reservedBytes.joinToString(",")
                system = false
            }
        }
        if (protocol == "hysteria") {
            checkKeys(settings, setOf("version", "address", "port"), "Hysteria")
            require(boundedInt(settings, "version", 0, 0, Int.MAX_VALUE) == 2 &&
                accountString(stream, "network") == "hysteria" && accountString(stream, "security") == "tls") { "Only Xray Hysteria2 with TLS is supported" }
            checkKeys(stream, setOf("network", "security", "hysteriaSettings", "tlsSettings", "finalmask", "sockopt"), "Hysteria2 stream")
            checkKeys(obj(stream, "sockopt"), setOf("domainStrategy", "happyEyeballs"), "Hysteria2 socket")
            val hy = obj(stream, "hysteriaSettings")
            checkKeys(hy, setOf("version", "auth"), "Hysteria2")
            require(boundedInt(hy, "version", 2, 0, Int.MAX_VALUE) == 2) { "Unsupported Xray Hysteria version" }
            val tls = XrayTlsImport.options(stream, "tls")
            checkKeys(tls, setOf("serverName", "alpn", "allowInsecure"), "Hysteria2 TLS")
            val alpnValues = XrayTlsImport.list(tls, "alpn")
            require(alpnValues.isEmpty() || alpnValues == listOf("h3")) { "Unsupported Hysteria2 ALPN" }
            val mask = obj(stream, "finalmask")
            checkKeys(mask, setOf("udp"), "Hysteria2 finalmask")
            val masks = mask.optJSONArray("udp")?.let(::objects).orEmpty()
            require(masks.size <= 1 && (!mask.has("udp") || mask.isNull("udp") || mask.optJSONArray("udp") != null)) {
                "Multiple or invalid Hysteria2 masks"
            }
            val obfs = masks.singleOrNull()?.let {
                checkKeys(it, setOf("type", "settings"), "Hysteria2 mask")
                require(accountString(it, "type") == "salamander") { "Unsupported Hysteria2 mask" }
                val opts = obj(it, "settings")
                checkKeys(opts, setOf("password"), "Salamander")
                requiredAccountString(opts, "password")
            }.orEmpty()
            return HysteriaBean().apply {
                protocolVersion = 2
                serverAddress = requiredAccountString(settings, "address")
                serverPort = checkedPort(settings)
                serverPorts = serverPort.toString()
                authPayload = requiredAccountString(hy, "auth")
                authPayloadType = HysteriaBean.TYPE_STRING
                sni = XrayTlsImport.string(tls, "serverName")
                alpn = alpnValues.joinToString(",")
                allowInsecure = XrayTlsImport.bool(tls, "allowInsecure")
                obfuscation = obfs
                hy2ObfsType = "salamander"
            }
        }
        val server = singleServer(settings)
        val bean: AbstractBean = when (protocol) {
            "http", "socks" -> {
                checkKeys(server, setOf("address", "port", "user", "pass", "users", "level", "email"), "proxy account")
                val (usernameValue, passwordValue) = credentials(server)
                if (protocol == "http") HttpBean().apply {
                    username = usernameValue
                    password = passwordValue
                } else {
                    plainStream(stream)
                    SOCKSBean().apply {
                        this.protocol = SOCKSBean.PROTOCOL_SOCKS5
                        username = usernameValue
                        password = passwordValue
                    }
                }
            }
            "shadowsocks" -> {
                plainStream(stream)
                checkKeys(server, setOf("address", "port", "method", "password", "level", "email"), "Shadowsocks")
                ShadowsocksBean().apply {
                    method = requiredAccountString(server, "method")
                    require(method in setOf("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305",
                        "chacha20-poly1305", "xchacha20-ietf-poly1305", "xchacha20-poly1305",
                        "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305")) {
                        "Unsupported Xray Shadowsocks cipher"
                    }
                    password = requiredAccountString(server, "password")
                }
            }
            else -> error("Unsupported Xray protocol")
        }
        bean.serverAddress = requiredAccountString(server, "address")
        bean.serverPort = checkedPort(server)
        bean.initializeDefaultValues()
        if (bean is HttpBean) {
            readStream(bean, stream)
            require(bean.type == "tcp" && bean.realityPubKey.isBlank()) { "Unsupported Xray HTTP proxy transport" }
        }
        return bean
    }

    private fun transportBoolean(value: JSONObject, key: String): Boolean {
        if (!value.has(key) || value.isNull(key)) return false
        return value.opt(key) as? Boolean ?: throw IllegalArgumentException("Invalid Xray $key")
    }

    private fun transportSeconds(value: JSONObject, key: String): Int {
        if (!value.has(key) || value.isNull(key)) return 0
        return value.opt(key)?.toString()?.toIntOrNull()?.takeIf { it >= 0 }
            ?: throw IllegalArgumentException("Invalid Xray $key")
    }

    private fun kcpNumber(value: JSONObject, key: String): String {
        if (!value.has(key) || value.isNull(key)) return ""
        val number = value.opt(key)?.toString()?.toLongOrNull()
        require(number != null && number in 1L..4294967295L) { "Invalid Xray mKCP $key" }
        return number.toString()
    }

    private fun readStream(bean: StandardV2RayBean, stream: JSONObject) {
        fun normalizedNetwork(value: String) = when (value) {
            "raw" -> "tcp"
            "splithttp" -> "xhttp"
            "mkcp" -> "kcp"
            else -> value
        }
        val namedNetwork = accountString(stream, "network")
        val method = accountString(stream, "method")
        require(namedNetwork.isBlank() || method.isBlank() || normalizedNetwork(namedNetwork) == normalizedNetwork(method)) {
            "Conflicting Xray network and method"
        }
        val network = namedNetwork.ifBlank { method.ifBlank { "tcp" } }
        val security = XrayTlsImport.string(stream, "security", "none")
        val tls = XrayTlsImport.options(stream, security)
        bean.security = if (security in setOf("tls", "reality")) "tls" else "none"
        if (security == "tls") {
            checkKeys(tls, XrayTlsImport.tlsKeys, "TLS")
            bean.sni = XrayTlsImport.string(tls, "serverName")
            bean.utlsFingerprint = XrayTlsImport.fingerprint(tls, false)
            bean.allowInsecure = XrayTlsImport.bool(tls, "allowInsecure")
            bean.tlsDisableSni = XrayTlsImport.bool(tls, "disableSNI")
            bean.alpn = XrayTlsImport.list(tls, "alpn").joinToString(",")
            val (min, max) = XrayTlsImport.versions(tls)
            bean.tlsMinVersion = min
            bean.tlsMaxVersion = max
            bean.tlsCipherSuites = XrayTlsImport.string(tls, "cipherSuites").replace(':', ',')
            bean.tlsCurves = XrayTlsImport.list(tls, "curvePreferences").joinToString(",")
        } else if (security == "reality") {
            checkKeys(tls, XrayTlsImport.realityKeys, "REALITY")
            bean.sni = XrayTlsImport.string(tls, "serverName")
            bean.utlsFingerprint = XrayTlsImport.fingerprint(tls, true)
            bean.realityPubKey = XrayTlsImport.publicKey(tls)
            bean.realityShortId = XrayTlsImport.string(tls, "shortId")
            bean.realityMldsa65Verify = XrayTlsImport.mldsa(tls)
            bean.realityHybridMode = XrayTlsImport.hybrid(tls)
        }
        val sock = obj(stream, "sockopt")
        // Ignore Xray-specific address selection and connection racing.
        // The app's global DNS and sing-box dialer remain authoritative.
        checkKeys(sock, setOf("tcpFastOpen", "tcpKeepAliveInterval", "tcpKeepAliveIdle", "domainStrategy", "happyEyeballs"), "socket options")
        val dialer = JSONObject()
        if (sock.has("tcpFastOpen")) {
            val fastOpen = sock.opt("tcpFastOpen")
            require(fastOpen is Boolean) { "Unsupported Xray tcpFastOpen value" }
            dialer.put("tcp_fast_open", fastOpen)
        }
        // Xray uses seconds here; negative values have special meanings.
        for ((from, to) in listOf("tcpKeepAliveInterval" to "tcp_keep_alive_interval", "tcpKeepAliveIdle" to "tcp_keep_alive")) {
            if (sock.has(from)) {
                val seconds = sock.opt(from)?.toString()?.toLongOrNull()
                require(seconds != null && seconds >= 0) { "Unsupported Xray $from value" }
                if (seconds > 0) dialer.put(to, "${seconds}s")
            }
        }
        if (dialer.length() > 0) bean.outboundDialer = dialer.toString()
        require(!(stream.has("rawSettings") && !stream.isNull("rawSettings") &&
            stream.has("tcpSettings") && !stream.isNull("tcpSettings"))) { "Conflicting Xray RAW/TCP settings" }
        require(!(stream.has("xhttpSettings") && !stream.isNull("xhttpSettings") &&
            stream.has("splithttpSettings") && !stream.isNull("splithttpSettings"))) { "Conflicting Xray XHTTP/SplitHTTP settings" }
        val transportKey = when (network) {
            "raw", "tcp" -> if (stream.has("rawSettings")) "rawSettings" else "tcpSettings"
            "ws" -> "wsSettings"
            "httpupgrade" -> "httpupgradeSettings"
            "grpc" -> "grpcSettings"
            "xhttp", "splithttp" -> if (stream.has("xhttpSettings")) "xhttpSettings" else "splithttpSettings"
            "kcp", "mkcp" -> "kcpSettings"
            else -> throw IllegalArgumentException("Unsupported Xray transport: $network")
        }
        checkKeys(stream, setOf("network", "method", "security", "tlsSettings", "realitySettings", "sockopt", transportKey), "stream settings")
        val t = obj(stream, transportKey)
        bean.type = when (network) { "raw" -> "tcp"; "splithttp" -> "xhttp"; "mkcp" -> "kcp"; else -> network }
        when (bean.type) {
            "tcp" -> {
                checkKeys(t, setOf("header"), "RAW")
                val header = obj(t, "header")
                checkKeys(header, setOf("type"), "RAW header")
                require(accountString(header, "type", "none") == "none") { "Xray RAW HTTP header requires separate conversion" }
            }
            "ws", "httpupgrade" -> {
                checkKeys(t, setOf("host", "path", "headers"), "HTTP transport")
                bean.host = accountString(t, "host")
                bean.path = accountString(t, "path", "/")
                require(bean.path.substringAfter('?', "").split('&').none { it.substringBefore('=') == "ed" }) {
                    "Xray transport early data requires explicit conversion"
                }
                val headers = obj(t, "headers")
                val lines = mutableListOf<String>()
                val seenHeaders = mutableSetOf<String>()
                for (key in headers.keys()) {
                    val value = accountString(headers, key)
                    require(!headers.isNull(key) && key.isNotBlank() &&
                        key.none { it <= ' ' || it == ':' || it == '\u007f' } &&
                        !value.contains('\n') && !value.contains('\r')) { "Invalid HTTP header" }
                    require(seenHeaders.add(key.lowercase(java.util.Locale.ROOT))) { "Duplicate HTTP header: $key" }
                    if (key.equals("host", true)) {
                        require(bean.type == "ws") { "HTTPUpgrade Host must be specified separately" }
                        require(bean.host.isBlank() || bean.host == value) { "Conflicting WebSocket Host fields" }
                        if (bean.host.isBlank()) bean.host = value
                    } else lines.add("$key: $value")
                }
                bean.transportHeaders = lines.joinToString("\n")
            }
            "grpc" -> {
                checkKeys(t, setOf("serviceName", "authority", "mode", "multiMode", "idle_timeout", "health_check_timeout", "permit_without_stream"), "gRPC")
                for (field in listOf("mode", "multiMode")) {
                    if (t.has(field) && t.opt(field) != false) throw XrayMemberField(field)
                }
                val authority = if (t.has("authority")) t.opt("authority") as? String
                    ?: throw XrayMemberField("authority") else ""
                // grpc-go uses the passthrough target when Reality has no authority.
                val address = bean.serverAddress.removeSurrounding("[", "]")
                bean.grpcAuthority = checkedGrpcAuthority(when {
                    authority.isNotEmpty() -> authority
                    !strict && !t.has("authority") -> ""
                    security == "tls" && bean.sni.isNotEmpty() -> bean.sni
                    ':' in address -> "[$address]:${bean.serverPort}"
                    security == "reality" || address.all { it.isDigit() || it == '.' } -> "$address:${bean.serverPort}"
                    else -> address
                })
                bean.path = accountString(t, "serviceName")
                bean.grpcIdleTimeout = transportSeconds(t, "idle_timeout")
                bean.grpcPingTimeout = transportSeconds(t, "health_check_timeout")
                bean.grpcPermitWithoutStream = transportBoolean(t, "permit_without_stream")
            }
            "xhttp" -> {
                bean.host = accountString(t, "host")
                bean.path = accountString(t, "path", "/")
                bean.xhttpMode = accountString(t, "mode", "auto").ifBlank { "auto" }
                val extra = XhttpExtra.extractTransportExtra(t)
                bean.xhttpExtra = if (extra.length() == 0) "" else extra.toString()
                XhttpExtra.toSingBox(bean.xhttpExtra, bean.xhttpMode, security == "reality")
            }
            "kcp" -> {
                checkKeys(t, setOf("mtu", "tti", "uplinkCapacity", "downlinkCapacity", "congestion", "readBufferSize", "writeBufferSize", "header", "seed"), "mKCP")
                bean.kcpMtu = kcpNumber(t, "mtu")
                bean.kcpTti = kcpNumber(t, "tti")
                bean.kcpUp = kcpNumber(t, "uplinkCapacity")
                bean.kcpDown = kcpNumber(t, "downlinkCapacity")
                bean.kcpRead = kcpNumber(t, "readBufferSize")
                bean.kcpWrite = kcpNumber(t, "writeBufferSize")
                bean.kcpCongestion = transportBoolean(t, "congestion")
                val header = obj(t, "header")
                checkKeys(header, setOf("type"), "mKCP header")
                bean.kcpHeader = accountString(header, "type")
                bean.kcpSeed = accountString(t, "seed")
            }
        }
    }
}
