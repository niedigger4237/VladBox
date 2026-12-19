package com.niefigger.hub.config.wireguard.proton

import org.json.JSONArray
import org.json.JSONObject
import org.bouncycastle.util.encoders.Base64

/** Offline catalog exported by the public-metadata decoder (schema version 1).
 * Never changes a profile implicitly; requires both address and peer key to match.
 */
internal object ProtonEndpointCatalog {
    enum class Transport(val apiName: String) {
        UDP("WireGuardUDP"), TCP("WireGuardTCP"), STEALTH("WireGuardTLS"), TCP_BYEDPI("WireGuardTCP")
    }
    data class Entry(val ipv4: String?, val ports: List<Int>?)
    data class Record(
        val commonIp: String?, val publicKey: String, val online: Boolean,
        val entries: Map<Transport, Entry>
    )
    enum class State { MATCH, NO_MATCH, AMBIGUOUS, OFFLINE, INVALID_ENDPOINT, PORT_REQUIRED }
    data class Resolution(val state: State, val host: String? = null, val port: Int? = null,
                          val ports: List<Int> = emptyList())

    private fun ip(value: Any?): String? {
        val text = value as? String ?: return null
        val parts = text.split('.')
        return text.takeIf { parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it in '0'..'9' } &&
                (part.length == 1 || part[0] != '0') && (part.toIntOrNull() ?: -1) in 0..255
        } }
    }

    private fun key(value: Any?): String? {
        val text = value as? String ?: return null
        if (!text.matches(Regex("[A-Za-z0-9+/]{43}="))) return null
        return try {
            val bytes = Base64.decode(text)
            text.takeIf { bytes.size == 32 && bytes.any { it != 0.toByte() } &&
                Base64.toBase64String(bytes) == text }
        } catch (_: Exception) { null }
    }

    private fun integer(value: Any?): Int? {
        val n = value as? Number ?: return null
        return n.toInt().takeIf { n.toDouble() == it.toDouble() }
    }

    private fun ports(value: Any?): List<Int>? {
        if (value == null || value == JSONObject.NULL) return null
        require(value is JSONArray && value.length() <= 65535) { "Invalid catalog ports" }
        return (0 until value.length()).map {
            integer(value.opt(it))?.takeIf { p -> p in 1..65535 }
                ?: throw IllegalArgumentException("Invalid catalog port")
        }.distinct()
    }

    fun parse(text: String): List<Record> {
        require(text.length <= 32 * 1024 * 1024) { "Catalog too large" }
        val root = JSONObject(text)
        require(integer(root.opt("schema_version")) == 1) { "Unsupported catalog schema" }
        val rows = root.getJSONArray("records")
        require(rows.length() <= 50000) { "Too many catalog records" }
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.getJSONObject(i)
            val peer = key(row.opt("X25519PublicKey")) ?: return@mapNotNull null
            if (integer(row.opt("tier")) !in setOf(0, 1, 2)) return@mapNotNull null
            val protocol = row.getJSONObject("EntryPerProtocol")
            val entries = Transport.values().filter { it != Transport.TCP_BYEDPI }.mapNotNull { t ->
                if (!protocol.has(t.apiName)) null else {
                    val item = protocol.optJSONObject(t.apiName)
                        ?: throw IllegalArgumentException("Invalid catalog transport")
                    t to Entry(ip(item.opt("IPv4")), ports(item.opt("Ports")))
                }
            }.toMap()
            Record(ip(row.opt("EntryIP")), peer,
                integer(row.opt("logical_status")) == 1 && integer(row.opt("Status")) == 1,
                entries)
        }.distinct()
    }

    /** Global ports must be supplied explicitly from trusted client config or manual choice.
     * An explicit invalid transport address is never replaced with the common address.
     */
    fun resolve(records: List<Record>, sourceHost: String, sourceKey: String,
                transport: Transport, globalPorts: List<Int> = emptyList(),
                selectedPort: Int? = null): Resolution {
        val host = ip(sourceHost) ?: return Resolution(State.NO_MATCH)
        val peer = key(sourceKey) ?: return Resolution(State.NO_MATCH)
        val matches = records.filter { it.publicKey == peer &&
            (it.commonIp == host || it.entries.values.any { e -> e.ipv4 == host }) }.distinct()
        if (matches.isEmpty()) return Resolution(State.NO_MATCH)
        if (matches.size != 1) return Resolution(State.AMBIGUOUS)
        val record = matches.single()
        if (!record.online) return Resolution(State.OFFLINE)
        val entry = record.entries[if (transport == Transport.TCP_BYEDPI) Transport.TCP else transport]
        if (transport == Transport.TCP_BYEDPI && entry == null) return Resolution(State.INVALID_ENDPOINT)
        val target = (if (entry == null) record.commonIp else entry.ipv4)
            ?: return Resolution(State.INVALID_ENDPOINT)
        require(globalPorts.all { it in 1..65535 }) { "Invalid global port" }
        val choices = (entry?.ports ?: globalPorts).distinct()
        if (selectedPort != null) {
            require(selectedPort in 1..65535) { "Invalid selected port" }
            if (choices.isNotEmpty() && selectedPort !in choices)
                return Resolution(State.PORT_REQUIRED, target, ports = choices)
        }
        val port = selectedPort ?: choices.singleOrNull()
            ?: return Resolution(State.PORT_REQUIRED, target, ports = choices)
        return Resolution(State.MATCH, target, port, choices)
    }
}
