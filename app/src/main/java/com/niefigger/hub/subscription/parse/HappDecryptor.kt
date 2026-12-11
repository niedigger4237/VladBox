package com.niefigger.hub.subscription.parse

import com.niefigger.hub.util.encoding.Base64Codec
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.PrivateKey
import java.security.interfaces.RSAKey
import java.util.Locale
import javax.crypto.Cipher
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter

/** Local decoding with caller-provided keys. Never log an input or plaintext. */
internal object HappDecryptor {
    private const val MAX_INPUT = 65536
    private const val MAX_URL = 16384
    private val legacy = listOf("crypt", "crypt2", "crypt3", "crypt4")

    sealed class Result {
        class Plaintext(val value: String) : Result()
        object NoKey : Result()
        object Unsupported : Result()
        object Invalid : Result()
    }

    fun decrypt(link: String, keys: HappKeyProvider): Result {
        if (link.length > MAX_INPUT || !link.startsWith("happ://", true)) return Result.Invalid
        val rest = link.substring(7)
        val action = rest.substringBefore('/').lowercase(Locale.ROOT)
        val payload = rest.substringAfter('/', "")
        if (payload.isEmpty()) return Result.Invalid
        return try {
            val generation = legacy.indexOf(action)
            val plaintext = when {
                generation >= 0 -> {
                    val key = keys.legacyKey(generation + 1) ?: return Result.NoKey
                    rsaBlocks(decode64(payload), key)
                }
                action == "crypt5" -> decrypt5(payload, keys) ?: return Result.NoKey
                else -> return Result.Unsupported
            }
            if (plaintext.size !in 1..MAX_URL) Result.Invalid
            else Result.Plaintext(utf8(plaintext))
        } catch (_: Exception) {
            Result.Invalid
        }
    }

    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()

    private fun decode64(text: String): ByteArray {
        require(text.isNotEmpty() && text.length <= MAX_INPUT)
        return Base64Codec.decode(text.replace('-', '+').replace('_', '/'))
    }

    private fun rsaBlocks(bytes: ByteArray, key: PrivateKey, single: Boolean = false): ByteArray {
        val rsa = key as? RSAKey ?: error("RSA key required")
        val block = (rsa.modulus.bitLength() + 7) / 8
        require(block in 128..1024 && bytes.isNotEmpty() && bytes.size % block == 0)
        require(!single || bytes.size == block)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, key)
        val result = ByteArrayOutputStream()
        for (offset in bytes.indices step block) {
            val part = cipher.doFinal(bytes, offset, block)
            require(result.size() + part.size <= MAX_URL)
            result.write(part)
            part.fill(0)
        }
        return result.toByteArray()
    }

    // The reference format stores its marker in the outer four-byte fields.
    // No bundled marker registry is used: the caller owns key selection.
    private fun decrypt5(payload: String, keys: HappKeyProvider): ByteArray? {
        val frame = payload.toByteArray(Charsets.UTF_8)
        require(frame.size in 21..MAX_INPUT)
        for (i in 0..frame.size - 4 step 4) {
            val a = frame[i]
            val b = frame[i + 1]
            frame[i] = frame[i + 2]
            frame[i + 1] = frame[i + 3]
            frame[i + 2] = a
            frame[i + 3] = b
        }
        val marker = utf8(frame.copyOfRange(0, 4) + frame.copyOfRange(frame.size - 4, frame.size))
        val key = keys.crypt5Key(marker) ?: return null
        val body = frame.copyOfRange(4, frame.size - 4)
        // Both layouts must authenticate. Try the compact header, then the
        // extended header; never return a partial or unauthenticated URL.
        for (header in listOf(12, 22)) {
            try {
                return decrypt5Body(body, key, header)
            } catch (_: Exception) {
                // Deliberately suppress provider and payload details.
            }
        }
        error("Invalid authenticated envelope")
    }

    private fun decrypt5Body(body: ByteArray, rsaKey: PrivateKey, header: Int): ByteArray {
        require(body.size > header)
        var end = header
        while (end < body.size && body[end].toInt() in 48..57) end++
        require(end > header && end < body.size && end - header <= 6)
        val length = utf8(body.copyOfRange(header, end)).toInt()
        val start = end + 1
        require(length > 0 && length < body.size - start)
        val encrypted = decode64(utf8(body.copyOfRange(start, start + length)))
        val wrapped = decode64(utf8(body.copyOfRange(start + length, body.size)))
        val recovered = rsaBlocks(wrapped, rsaKey, single = true)
        val sessionKey = decode64(utf8(swapPairs(recovered)))
        recovered.fill(0)
        require(sessionKey.size == 32)
        try {
            if (header == 22) {
                for (i in sessionKey.indices) {
                    sessionKey[i] = (sessionKey[i].toInt() xor body[14 + i % 8].toInt()).toByte()
                }
            }
            require(encrypted.size >= 16)
            val aead = ChaCha20Poly1305()
            aead.init(false, AEADParameters(KeyParameter(sessionKey), 128, body.copyOfRange(0, 12)))
            val output = ByteArray(aead.getOutputSize(encrypted.size))
            val written = aead.processBytes(encrypted, 0, encrypted.size, output, 0)
            val total = written + aead.doFinal(output, written)
            return decode64(utf8(swapPairs(output.copyOf(total))))
        } finally {
            sessionKey.fill(0)
        }
    }

    private fun swapPairs(bytes: ByteArray): ByteArray {
        var i = 0
        while (i + 1 < bytes.size) {
            val first = bytes[i]
            bytes[i] = bytes[i + 1]
            bytes[i + 1] = first
            i += 2
        }
        return bytes
    }
}
