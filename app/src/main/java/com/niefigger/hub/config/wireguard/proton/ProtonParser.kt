package com.niefigger.hub.config.wireguard.proton

import java.util.Locale
import org.bouncycastle.util.encoders.Base64
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation

internal object ProtonParser {
    data class Source(val name: String, val text: String) {
        override fun toString() = "Source(redacted)"
    }
    data class Config(
        val name: String,
        val privateKey: String,
        val publicKey: String,
        val presharedKey: String?,
        val addresses: List<String>,
        val dns: List<String>,
        val allowedIps: List<String>,
        val host: String,
        val awg: Map<String, String>,
        val port: Int = 51820,
        val mtu: Int? = null,
        val keepalive: Int? = null
    ) {
        override fun toString() = "Config(redacted)"
    }
    private val awgKeys = listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4",
        "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5",
        "headerprotectionkey", "randomtrailers")

    private val fieldName = Regex("[a-z][a-z0-9_-]*")
    private val unsignedNumber = Regex("[0-9]{1,5}")
    private val keyPattern = Regex("[A-Za-z0-9+/]{43}=")
    private val freeName = Regex("#\\s*([A-Z]{2}-FREE#?\\d+)")
    private val confSuffix = Regex("\\.conf$", RegexOption.IGNORE_CASE)

    private val interfaceLists = setOf("address", "dns")
    private val peerLists = setOf("allowedips")
    private val interfaceFields = interfaceLists + setOf("privatekey", "mtu", "listenport", "table")
    private val peerFields = peerLists + setOf("publickey", "presharedkey", "endpoint", "persistentkeepalive")

    fun parse(source: Source): Config = parse(source, handshake = false)

    fun parse(source: Source, handshake: Boolean): Config {
        val iface = linkedMapOf<String, String>()
        val peer = linkedMapOf<String, String>()
        var section = ""
        var seenInterface = false
        var seenPeer = false
        var peerName: String? = null
        var firstPeerHeader = false
        for ((index, raw) in source.text.removePrefix("\uFEFF").lineSequence().withIndex()) {
            val lineNumber = index + 1
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") || trimmed.startsWith(";")) {
                if (firstPeerHeader && peerName == null) {
                    peerName = trimmed.drop(1).trim().takeIf { it.isNotEmpty() }
                }
                firstPeerHeader = false
                continue
            }
            // WireGuard uses # for trailing comments. Preserve '=' in keys.
            val line = trimmed.substringBefore('#').trim()
            if (line.startsWith("[")) {
                require(line.endsWith("]")) { "Invalid section header at line $lineNumber" }
                section = line.substring(1, line.length - 1).trim().lowercase(Locale.ROOT)
                when (section) {
                    "interface" -> {
                        require(!seenInterface && !seenPeer) { "Unexpected [Interface] section at line $lineNumber" }
                        seenInterface = true
                    }
                    "peer" -> {
                        require(seenInterface) { "[Interface] must precede [Peer]" }
                        if (handshake && seenPeer) throw HandshakeIssue(ProtonDiagnostics.Code.HD_PEER)
                        require(!seenPeer) { "Multiple [Peer] sections are not supported" }
                        seenPeer = true
                    }
                    else -> throw IllegalArgumentException("Unsupported section at line $lineNumber")
                }
                firstPeerHeader = section == "peer"
                continue
            }
            firstPeerHeader = false
            require(section.isNotEmpty()) { "Configuration field outside a section at line $lineNumber" }
            val eq = line.indexOf('=')
            require(eq > 0) { "Expected key = value at line $lineNumber" }
            val key = line.substring(0, eq).trim().lowercase(Locale.ROOT)
            require(key.matches(fieldName)) { "Invalid field name at line $lineNumber" }
            val value = line.substring(eq + 1).trim()
            require(value.none { it.isISOControl() && it != '\t' }) { "Invalid field value at line $lineNumber" }
            val target = if (section == "interface") iface else peer
            val lists = if (section == "interface") interfaceLists else peerLists
            val fields = if (section == "interface") interfaceFields else peerFields
            val misplaced = if (section == "interface") peerFields else interfaceFields
            require(key !in misplaced) { "Field in wrong section at line $lineNumber" }
            // Unknown wg-quick/extensions are never executed or copied.
            if (key !in fields && key !in awgKeys) continue
            if (key in lists && target.containsKey(key)) {
                target[key] = target.getValue(key) + "," + value
            } else {
                require(!target.containsKey(key)) { "Duplicate field at line $lineNumber" }
                target[key] = value
            }
        }
        require(seenInterface) { "Missing [Interface] section" }
        require(seenPeer) { "Missing [Peer] section" }
        fun required(map: Map<String, String>, key: String, label: String): String =
            map[key]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Missing $label")
        fun split(value: String, label: String): List<String> {
            if (value.isBlank()) return emptyList()
            val values = value.split(',').map { it.trim() }
            require(values.all { it.isNotEmpty() }) { "Empty entry in $label" }
            return values.distinct()
        }
        fun <T> field(code: ProtonDiagnostics.Code, parse: () -> T): T =
            if (handshake) HandshakeIssue.checked(code, parse) else parse()
        val endpoint = field(ProtonDiagnostics.Code.HD_PEER) {
            WarpConfigValidation.endpoint(required(peer, "endpoint", "Endpoint"))
        }
        val host = endpoint.substringBeforeLast(':').removeSurrounding("[", "]")
        val addresses = split(required(iface, "address", "Address"), "Address").map(ProtonNetwork::address).distinct()
        val allowed = split(required(peer, "allowedips", "AllowedIPs"), "AllowedIPs").map(ProtonNetwork::route).distinct()
        val dns = field(ProtonDiagnostics.Code.HD_DNS) {
            split(iface["dns"].orEmpty(), "DNS").map(ProtonNetwork::dns).distinct()
        }
        require(addresses.isNotEmpty() && allowed.isNotEmpty()) { "Empty Address or AllowedIPs" }
        val name = peerName ?: freeName.find(source.text)?.groupValues?.get(1)
            ?: source.name.replace(confSuffix, "")
        fun number(map: Map<String, String>, key: String, label: String, range: IntRange): Int? {
            val raw = map[key] ?: return null
            val value = raw.toIntOrNull()
            require(raw.matches(unsignedNumber) && value != null && value in range) {
                "Invalid $label"
            }
            return value
        }
        return Config(name, wireGuardKey(required(iface, "privatekey", "PrivateKey"), "PrivateKey"),
            wireGuardKey(required(peer, "publickey", "PublicKey"), "PublicKey"),
            peer["presharedkey"]?.let { wireGuardKey(it, "PresharedKey", allowZero = true) },
            addresses, dns, allowed, host,
            awgKeys.mapNotNull { key -> (iface[key]?.takeIf { it.isNotBlank() } ?: peer[key]?.takeIf { it.isNotBlank() })?.let { key to it } }.toMap(),
            port = endpoint.substringAfterLast(':').toInt(),
            mtu = number(iface, "mtu", "MTU", 576..65535),
            keepalive = number(peer, "persistentkeepalive", "PersistentKeepalive", 0..65535))
    }
    private fun wireGuardKey(value: String, label: String, allowZero: Boolean = false): String {
        require(value.matches(keyPattern)) { "Invalid $label" }
        val bytes = Base64.decode(value)
        try {
            require(bytes.size == 32 && Base64.toBase64String(bytes) == value &&
                (allowZero || bytes.any { it != 0.toByte() })) { "Invalid $label" }
        } finally {
            bytes.fill(0)
        }
        return value
    }
}
