package com.niefigger.hub.subscription.keys

import java.security.KeyPairGenerator
import org.junit.Assert.*
import org.junit.Test

class HappAuthorizedKeyTest {
    @Test fun onlyExactAuthorizedHttpsOriginMatches() {
        val origin = HappAuthorizedKey.origin("https://EXAMPLE.org:443/")
        assertEquals("https://example.org", origin)
        assertTrue(HappAuthorizedKey.matchesOrigin("https://example.org/sub?token=fixture", origin))
        for (url in listOf("http://example.org/sub", "https://example.org:8443/sub",
            "https://example.org.evil.test/sub", "https://user@example.org/sub"))
            assertFalse(HappAuthorizedKey.matchesOrigin(url, origin))
        assertTrue(runCatching { HappAuthorizedKey.origin("https://example.org/sub") }.isFailure)
    }

    @Test fun individualKeyValidationRejectsMalformedOrOversizedInput() {
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        val der = HappAuthorizedKey.read(key.encoded.inputStream())
        assertEquals(key, HappAuthorizedKey.parse(der))
        der.fill(0)
        assertTrue(runCatching { HappAuthorizedKey.read(ByteArray(16385).inputStream()) }.isFailure)
        assertTrue(runCatching { HappAuthorizedKey.read(byteArrayOf(1, 2, 3).inputStream()) }.isFailure)
        assertTrue(runCatching { HappAuthorizedKey.slot("../fixture") }.isFailure)
    }
}
