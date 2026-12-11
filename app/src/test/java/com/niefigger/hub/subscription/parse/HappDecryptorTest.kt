package com.niefigger.hub.subscription.parse

import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.subscription.resolve.HappLinkAdapter
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import java.security.KeyPairGenerator
import java.security.PrivateKey
import javax.crypto.Cipher
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.Assert.*
import org.junit.Test

/** Only freshly generated RSA keys and synthetic example.org URLs. */
class HappDecryptorTest {
    private val pair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val keys = object : HappKeyProvider {
        override fun legacyKey(generation: Int): PrivateKey? =
            pair.private.takeIf { generation in 1..4 }
        override fun crypt5Key(marker: String): PrivateKey? =
            pair.private.takeIf { marker == "TESTKEY1" }
    }

    private fun encrypt(bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pair.public)
        return cipher.doFinal(bytes)
    }

    private fun legacy(url: String, variant: String = "crypt"): String {
        val encrypted = url.toByteArray().asList().chunked(200)
            .flatMap { encrypt(it.toByteArray()).asList() }.toByteArray()
        return "happ://$variant/" + Base64Codec.encodeUrlWithoutPadding(encrypted)
    }

    private fun swapped(bytes: ByteArray, half: Int): ByteArray {
        val copy = bytes.copyOf()
        for (offset in 0..copy.size - 2 * half step 2 * half) {
            for (i in 0 until half) {
                val a = copy[offset + i]
                copy[offset + i] = copy[offset + i + half]
                copy[offset + i + half] = a
            }
        }
        return copy
    }

    private fun crypt5(url: String, salted: Boolean, tampered: Boolean = false): String {
        val nonce = "0123456789AB".toByteArray()
        val salt = "salt1234".toByteArray()
        val baseKey = ByteArray(32) { (it + 1).toByte() }
        val effective = baseKey.copyOf()
        if (salted) for (i in effective.indices) {
            effective[i] = (effective[i].toInt() xor salt[i % 8].toInt()).toByte()
        }
        val message = swapped(Base64Codec.encodeUrlWithoutPadding(url.toByteArray()).toByteArray(), 1)
        val aead = ChaCha20Poly1305()
        aead.init(true, AEADParameters(KeyParameter(effective), 128, nonce))
        val encrypted = ByteArray(aead.getOutputSize(message.size))
        val written = aead.processBytes(message, 0, message.size, encrypted, 0)
        assertEquals(encrypted.size, written + aead.doFinal(encrypted, written))
        if (tampered) encrypted[0] = (encrypted[0].toInt() xor 1).toByte()
        val encoded = Base64Codec.encodeUrlWithoutPadding(encrypted)
        val wrapped = Base64Codec.encodeUrlWithoutPadding(
            encrypt(swapped(Base64Codec.encodeUrlWithoutPadding(baseKey).toByteArray(), 1)))
        val header = if (salted) nonce + "XX".toByteArray() + salt else nonce
        val frame = "TEST".toByteArray() + header + (encoded.length.toString() + ":" + encoded + wrapped).toByteArray() + "KEY1".toByteArray()
        return "happ://crypt5/" + String(swapped(frame, 2), Charsets.UTF_8)
    }

    @Test fun legacyVariantsAndMultipleBlocks() {
        val url = "https://example.org/sub?token=" + "a".repeat(410)
        for (variant in listOf("crypt", "crypt2", "crypt3", "crypt4")) {
            assertEquals(HappSubscriptionLink.Result.Url(url), HappSubscriptionLink.parse(legacy(url, variant), keys))
        }
    }

    @Test fun authenticatedLayoutsAndTamperRejection() {
        val url = "https://example.org/sub?token=fixture"
        for (salted in listOf(false, true)) {
            assertEquals(HappSubscriptionLink.Result.Url(url), HappSubscriptionLink.parse(crypt5(url, salted), keys))
            assertEquals(HappSubscriptionLink.Result.Invalid, HappSubscriptionLink.parse(crypt5(url, salted, true), keys))
        }
    }

    @Test fun resolverUsesAnExplicitAuthorizedAdapter() {
        val url = "https://example.org/sub?token=fixture"
        val adapters = listOf(HappLinkAdapter(keys))
        assertEquals(url, SubscriptionResolver.resolve("happ://add/$url", adapters))
        val wrapped = legacy(url)
        assertEquals(url, SubscriptionResolver.resolve(wrapped, adapters))
        val source = adapters.single().prepareImport(wrapped)
        assertEquals(wrapped, source.storedLink)
        assertTrue(source.experimental)
        assertFalse(adapters.single().prepareImport("happ://add/$url").experimental)
        assertEquals(url, SubscriptionResolver.resolve(crypt5(url, false), adapters))
        assertEquals(url, SubscriptionResolver.resolve(crypt5(url, true), adapters))
        assertEquals(url, SubscriptionResolver.resolve(url, adapters))
    }

    @Test fun noBuiltInKeysOrUnsafePlaintext() {
        val link = legacy("https://example.org/sub")
        assertEquals(HappSubscriptionLink.Result.Encrypted, HappSubscriptionLink.parse(link))
        assertEquals(HappSubscriptionLink.Result.Invalid, HappSubscriptionLink.parse(legacy("file:///etc/passwd"), keys))
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val wrong = object : HappKeyProvider {
            override fun legacyKey(generation: Int): PrivateKey? = other.private
            override fun crypt5Key(marker: String): PrivateKey? = other.private
        }
        assertEquals(HappSubscriptionLink.Result.Invalid, HappSubscriptionLink.parse(link, wrong))
        assertEquals(HappSubscriptionLink.Result.Invalid, HappSubscriptionLink.parse("happ://crypt/A", keys))
    }
}
