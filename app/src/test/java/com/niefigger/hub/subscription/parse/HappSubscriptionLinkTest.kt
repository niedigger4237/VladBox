package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.importing.SubscriptionFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HappSubscriptionLinkTest {
    @Test fun plainAndEncodedUrlsPreserveCredentials() {
        val url = "https://example.org/sub?token=a%2Bb+c&v=1"
        assertEquals(HappSubscriptionLink.Result.Url(url), HappSubscriptionLink.parse("happ://add/$url"))
        assertEquals(HappSubscriptionLink.Result.Url(url), HappSubscriptionLink.parse(
            "happ://add/https%3A%2F%2Fexample.org%2Fsub%3Ftoken%3Da%252Bb%2Bc%26v%3D1"))
        assertEquals(HappSubscriptionLink.Result.Url("http://example.org/sub"),
            HappSubscriptionLink.parse("happ://add/http://example.org/sub"))
    }

    @Test fun rejectsInvalidAndRecognizesEncryptedWithoutDecoding() {
        for (input in listOf("happ://add/", "happ://add/file:///etc/passwd",
            "happ://add/https://", "happ://add/https://user@example.org/sub",
            "happ://add/https://example.org:0/sub", "happ://routing/add/x")) {
            assertEquals(HappSubscriptionLink.Result.Invalid, HappSubscriptionLink.parse(input))
        }
        for (variant in listOf("crypt", "crypt2", "crypt3", "crypt4", "crypt5", "crypto")) {
            assertEquals(HappSubscriptionLink.Result.Encrypted, HappSubscriptionLink.parse("happ://$variant/fixture"))
        }
    }

    @Test fun rawImportDispatchesToSubscriptionConfirmation() = runBlocking {
        val input = "happ://add/https://example.org/sub"
        val failure = runCatching { SubscriptionFormatParser.parseRaw(input) }.exceptionOrNull()
        assertTrue(failure is SubscriptionFoundException)
        assertEquals(input, (failure as SubscriptionFoundException).link)
    }
}
