/*
 * Format and public key material adapted from INCY-DEV/incy-link-encoder,
 * revision 455f00c34fa28d99b974bb30e9254b9f56fd7337 (go/incylink.go, go/keymat.go).
 *
 * MIT License
 *
 * Copyright (c) 2026 INCY LLC
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.niefigger.hub.subscription.parse

import com.niefigger.hub.util.encoding.Base64Codec
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.json.JSONTokener

/** Public INCY link encoding is obfuscation, not an authorization mechanism. */
internal object IncySubscriptionLink {
    private const val MAX_INPUT = 65536
    private const val MAX_URL = 16384
    private const val CRYPT = "incy://crypt1/"
    private val prefixes = listOf("incy://add/", "incy://import/", CRYPT)
    private val payloadPattern = Regex("[A-Za-z0-9_-]+")
    private val encodedHttp = Regex("https?%3a%2f%2f.*", RegexOption.IGNORE_CASE)

    // Only the two public slices required by the upstream derivation are retained.
    private const val PUBLIC_A = "ee876a063af704d7b409f1910d9731cc1419081ec08993a01270556873e1ef2d"
    private const val PUBLIC_B = "cf510df43b2ab97ea98478eee5f1b1cf80e3a484fc9369316ccd87e54b7997b7"
    private const val FINGERPRINT = "b6bf708471cc90043232967660aade86a50b4e57929db2e53c5fa34db624c08c"

    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { index -> text.substring(index * 2, index * 2 + 2).toInt(16).toByte() }

    private val key by lazy {
        val sha = MessageDigest.getInstance("SHA-256")
        val value = sha.digest("incydeepcrypt1v2026.06".toByteArray(Charsets.UTF_8) + hex(PUBLIC_A) + hex(PUBLIC_B))
        check(MessageDigest.isEqual(sha.digest(value), hex(FINGERPRINT)))
        SecretKeySpec(value, "AES")
    }

    class Decoded(val url: String, val name: String?, val wrapped: Boolean)

    fun recognizes(link: String): Boolean = prefixes.any { link.startsWith(it, ignoreCase = true) }

    fun parse(link: String): Decoded? {
        if (link.length > MAX_INPUT || !recognizes(link)) return null
        return try {
            if (link.startsWith(CRYPT, ignoreCase = true)) decodeCrypt(link.substring(CRYPT.length))
            else {
                val raw = link.substringAfter("://").substringAfter('/')
                val url = if (encodedHttp.matches(raw)) URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") else raw
                Decoded(validateUrl(url), null, false)
            }
        } catch (_: Exception) {
            // The link, plaintext and provider exceptions may contain credentials.
            null
        }
    }

    private fun decodeCrypt(payload: String): Decoded {
        val encoded = payload.trimEnd('/')
        require(payloadPattern.matches(encoded))
        val wire = Base64Codec.decodeUrl(encoded)
        require(wire.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wire.copyOfRange(0, 12)))
        val plaintext = cipher.doFinal(wire, 12, wire.size - 12)
        val decoded = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plaintext)).toString()
        } finally {
            plaintext.fill(0)
        }
        val reader = JSONTokener(decoded)
        val obj = reader.nextValue() as? JSONObject ?: error("Expected object")
        require(reader.nextClean() == '\u0000')
        require(obj.opt("v") == 1)
        val url = validateUrl(obj.opt("url") as? String ?: error("Missing URL"))
        val name = (obj.opt("n") as? String)?.trim()?.take(128)
            ?.takeIf { it.isNotBlank() && it.none { char -> char.isISOControl() } }
        return Decoded(url, name, true)
    }

    private fun validateUrl(url: String): String {
        require(url.length in 1..MAX_URL && url.none { it.isWhitespace() || it.isISOControl() })
        val uri = URI(url)
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true))
        require(!uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in -1..65535 && uri.port != 0)
        return url
    }
}
