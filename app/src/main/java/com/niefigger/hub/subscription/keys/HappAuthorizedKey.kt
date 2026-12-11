package com.niefigger.hub.subscription.keys

import com.niefigger.hub.util.encoding.Base64Codec
import java.net.URI
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.interfaces.RSAKey
import java.security.spec.PKCS8EncodedKeySpec
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.Locale

/** Provider-issued individual key and explicit subscription origin; no key discovery. */
internal object HappAuthorizedKey {
    private const val MAX_KEY_BYTES = 16384

    fun slot(value: String): String {
        val text = value.trim()
        require(text.matches(Regex("crypt(?:[234])?|crypt5:[A-Za-z0-9_-]{8}")))
        return text
    }

    fun origin(value: String): String {
        val uri = URI(value.trim())
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.port in -1..65535 && uri.port != 0)
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
        require(uri.rawQuery == null && uri.rawFragment == null)
        return canonicalOrigin(uri)
    }

    fun matchesOrigin(url: String, allowed: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme.equals("https", true) && uri.rawUserInfo == null && !uri.host.isNullOrBlank() &&
            uri.port in -1..65535 && uri.port != 0 && canonicalOrigin(uri) == allowed
    }.getOrDefault(false)

    private fun canonicalOrigin(uri: URI): String {
        val host = requireNotNull(uri.host).lowercase(Locale.ROOT)
        return "https://" + host + if (uri.port == -1 || uri.port == 443) "" else ":" + uri.port
    }

    fun read(input: InputStream): ByteArray {
        val buffer = ByteArray(4096)
        val output = ByteArrayOutputStream()
        try {
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(count > 0)
                require(output.size() + count <= MAX_KEY_BYTES)
                output.write(buffer, 0, count)
            }
            val raw = output.toByteArray()
            try {
                val text = raw.toString(Charsets.US_ASCII).trim()
                val der = if (text.startsWith("-----BEGIN PRIVATE KEY-----")) {
                    require(text.endsWith("-----END PRIVATE KEY-----"))
                    Base64Codec.decode(text.removePrefix("-----BEGIN PRIVATE KEY-----")
                        .removeSuffix("-----END PRIVATE KEY-----").filterNot { it.isWhitespace() })
                } else raw.copyOf()
                try {
                    parse(der)
                    return der
                } catch (e: Exception) {
                    der.fill(0)
                    throw e
                }
            } finally { raw.fill(0) }
        } finally { buffer.fill(0) }
    }

    fun parse(der: ByteArray): PrivateKey {
        require(der.size in 1..MAX_KEY_BYTES)
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
        require(((key as? RSAKey)?.modulus?.bitLength() ?: 0) in 2048..8192)
        return key
    }
}
