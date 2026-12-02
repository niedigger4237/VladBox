package io.nekohasekai.sagernet.fmt.v2ray

import org.json.JSONArray
import org.json.JSONObject

/** Shared validation for primary Xray TLS and XHTTP download TLS. */
internal object XrayTlsImport {
    private val hybridKeys = listOf("supportX25519MLKEM768", "support_x25519mlkem768", "support-x25519mlkem768")
    val realityKeys = setOf("serverName", "fingerprint", "publicKey", "password", "shortId",
        "mldsa65Verify", "pqv", "show", "spiderX") + hybridKeys
    val tlsKeys = setOf("serverName", "fingerprint", "allowInsecure", "disableSNI", "alpn",
        "minVersion", "maxVersion", "cipherSuites", "curvePreferences")

    fun string(value: JSONObject, key: String, default: String = ""): String {
        if (!value.has(key) || value.isNull(key)) return default
        return value.opt(key) as? String ?: throw IllegalArgumentException("Invalid Xray TLS $key")
    }

    fun bool(value: JSONObject, key: String): Boolean {
        if (!value.has(key) || value.isNull(key)) return false
        return value.opt(key) as? Boolean ?: throw IllegalArgumentException("Invalid Xray TLS $key")
    }

    fun list(value: JSONObject, key: String): List<String> {
        val raw = value.opt(key)
        val items = when (raw) {
            null, JSONObject.NULL -> emptyList()
            is String -> if (raw.isBlank()) emptyList() else raw.split(',')
            is JSONArray -> (0 until raw.length()).map {
                raw.opt(it) as? String ?: throw IllegalArgumentException("Invalid Xray TLS $key")
            }
            else -> throw IllegalArgumentException("Invalid Xray TLS $key")
        }
        require(items.all { it.isNotBlank() && it == it.trim() && ',' !in it && '\n' !in it && '\r' !in it }) {
            "Invalid Xray TLS $key entry"
        }
        return items
    }

    private fun active(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL, false -> false
        is Number -> value.toDouble() != 0.0
        is String -> value.isNotEmpty()
        is JSONObject -> value.keys().asSequence().any { active(value.opt(it)) }
        is JSONArray -> value.length() > 0
        else -> true
    }

    fun options(stream: JSONObject, security: String): JSONObject {
        require(security in setOf("", "none", "tls", "reality")) { "Unsupported Xray stream security: $security" }
        fun read(key: String): JSONObject =
            if (!stream.has(key) || stream.isNull(key)) JSONObject() else stream.getJSONObject(key)
        val tls = read("tlsSettings")
        val reality = read("realitySettings")
        require(security == "tls" || !active(tls)) { "Inactive Xray TLS settings contain active options" }
        require(security == "reality" || !active(reality)) { "Inactive Xray REALITY settings contain active options" }
        return when (security) {
            "tls" -> tls
            "reality" -> reality
            else -> JSONObject()
        }
    }

    fun versions(value: JSONObject): Pair<String, String> {
        val min = string(value, "minVersion")
        val max = string(value, "maxVersion")
        val supported = listOf("1.0", "1.1", "1.2", "1.3")
        require(min.isEmpty() || min in supported) { "Invalid Xray minimum TLS version" }
        require(max.isEmpty() || max in supported) { "Invalid Xray maximum TLS version" }
        require(min.isEmpty() || max.isEmpty() || supported.indexOf(min) <= supported.indexOf(max)) {
            "Invalid Xray TLS version range"
        }
        return min to max
    }

    private fun alias(value: JSONObject, first: String, second: String): String {
        val a = string(value, first)
        val b = string(value, second)
        require(a.isBlank() || b.isBlank() || a == b) { "Conflicting Xray REALITY $first/$second" }
        return a.ifBlank { b }
    }

    fun publicKey(value: JSONObject): String = alias(value, "password", "publicKey")
        .also { require(it.isNotBlank()) { "Missing Xray REALITY public key" } }

    fun mldsa(value: JSONObject): String = validateRealityMldsa65(alias(value, "mldsa65Verify", "pqv"))

    fun hybrid(value: JSONObject): String {
        val modes = hybridKeys.filter { value.has(it) && !value.isNull(it) }.map {
            val raw = value.get(it)
            require(raw is String || raw is Boolean || raw is Number) { "Invalid X25519MLKEM768 setting" }
            parseRealityHybridMode(raw.toString())
        }.distinct()
        require(modes.size <= 1) { "Conflicting X25519MLKEM768 settings" }
        return modes.firstOrNull() ?: "auto"
    }

    fun fingerprint(value: JSONObject, reality: Boolean): String {
        val fp = string(value, "fingerprint")
        require(!reality || fp != "none") { "REALITY requires a uTLS fingerprint" }
        return if (reality) fp.ifBlank { "chrome" } else fp.takeUnless { it == "none" }.orEmpty()
    }
}
