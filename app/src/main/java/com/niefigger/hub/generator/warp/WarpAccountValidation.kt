package com.niefigger.hub.generator.warp

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject

/** Validate the untrusted registration response before retaining account data.
 * Messages contain field names only, never server-supplied values or secrets. */
internal object WarpAccountValidation {
    fun result(response: JSONObject): JSONObject {
        require(response.opt("success") != false) { "Cloudflare API rejected the request" }
        return objectField(response, "result")
    }

    fun objectField(parent: JSONObject, name: String): JSONObject =
        requireNotNull(parent.optJSONObject(name)) { "Missing or invalid Cloudflare field: $name" }

    fun stringField(parent: JSONObject, name: String): String =
        requireNotNull(parent.opt(name) as? String) { "Missing or invalid Cloudflare field: $name" }

    fun id(value: String): String {
        require(value.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid Cloudflare account ID" }
        return value
    }

    fun token(value: String): String {
        require(value.isNotEmpty() && value.all { it in '!'..'~' }) { "Invalid Cloudflare account token" }
        return value
    }

    fun peerKey(value: String, key: X25519PrivateKeyParameters): String {
        require(value.matches(Regex("[A-Za-z0-9+/]{43}="))) { "Invalid WARP peer public key" }
        val decoded = Base64.decode(value)
        require(decoded.size == 32 && Base64.toBase64String(decoded) == value) {
            "Invalid WARP peer public key"
        }
        // X25519 rejects low-order public keys whose shared secret is all zero.
        val agreement = ByteArray(32)
        try {
            key.generateSecret(X25519PublicKeyParameters(decoded, 0), agreement, 0)
        } catch (_: IllegalStateException) {
            throw IllegalArgumentException("Invalid WARP peer public key")
        } finally {
            agreement.fill(0)
        }
        return value
    }

    private fun literal(value: String, bits: Int): String {
        val parts = value.split('/')
        require(parts.size in 1..2 && (parts.size == 1 ||
            (parts[1].matches(Regex("[0-9]{1,3}")) && parts[1].toInt() in 1..bits))) {
            "Invalid WARP IPv${if (bits == 32) 4 else 6} address prefix"
        }
        return parts[0]
    }

    fun ipv4(value: String): String {
        val host = literal(value, 32)
        val octets = host.split('.')
        require(octets.size == 4 && octets.all {
            it.matches(Regex("0|[1-9][0-9]{0,2}")) && it.toInt() in 0..255
        }) { "Invalid WARP IPv4 address" }
        val first = octets.first().toInt()
        require(first in 1..223 && first != 127) { "Invalid WARP IPv4 interface address" }
        return value
    }

    fun ipv6(value: String): String {
        val host = literal(value, 128)
        // Cloudflare supplies native IPv6 literals, not DNS names, zone IDs or
        // IPv4-mapped addresses. Validate locally without InetAddress lookup.
        val compressed = host.contains("::")
        val halves = if (compressed) host.split("::") else listOf(host)
        require(halves.size == if (compressed) 2 else 1) { "Invalid WARP IPv6 address" }
        val groups = halves.map { if (it.isEmpty()) emptyList() else it.split(':') }
        val explicit = groups.flatten()
        require(explicit.all { it.matches(Regex("[0-9a-fA-F]{1,4}")) } &&
            (if (compressed) explicit.size < 8 else explicit.size == 8)) {
            "Invalid WARP IPv6 address"
        }
        val words = if (compressed) groups[0] + List(8 - explicit.size) { "0" } + groups[1] else explicit
        val numbers = words.map { it.toInt(16) }
        require(numbers.any { it != 0 } &&
            !(numbers.take(7).all { it == 0 } && numbers[7] == 1) &&
            !(numbers.take(5).all { it == 0 } && numbers[5] == 0xffff) &&
            numbers[0] !in 0xff00..0xffff) { "Invalid WARP IPv6 interface address" }
        return value
    }
}
