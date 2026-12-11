package com.niefigger.hub.subscription.resolve

import com.niefigger.hub.subscription.parse.IncySubscriptionLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncyLinkAdapterTest {
    // Official MIT-licensed encoder's cross-platform vector, revision 455f00c34fa28d99b974bb30e9254b9f56fd7337.
    private val pinned = "incy://crypt1/AAECAwQFBgcICQoLNyIQL3rDwRZqnyoD8pGKSLXP6o8NdSXQVSSALNbbUyIr__tWGFUexdIfKvvmDnuDGbmBvuppfNef6aKNZUwOm4c-Sg"

    @Test fun independentUpstreamVectorAndStoredWrapper() {
        val url = "https://sub.example.com/test-vector"
        assertEquals(url, SubscriptionResolver.resolve(pinned))
        val source = requireNotNull(SubscriptionResolver.prepareImport(pinned))
        assertEquals(pinned, source.storedLink)
        assertEquals("INCY", source.label)
        assertFalse(source.toString().contains(pinned))
        assertEquals(url, SubscriptionResolver.resolve(source.storedLink))
        assertEquals(url, SubscriptionResolver.resolve("$pinned/"))
    }

    @Test fun plainSubscriptionWrappersPreserveUrl() {
        val url = "https://example.org/sub?token=a%2Bb+c&v=1"
        for (prefix in listOf("incy://add/", "incy://import/")) {
            assertTrue(SubscriptionImportClassifier.isExplicitSubscription(prefix + url))
            assertEquals(url, SubscriptionResolver.resolve(prefix + url))
            assertEquals(url, SubscriptionResolver.prepareImport(prefix + url)?.storedLink)
        }
        assertEquals(url, SubscriptionResolver.resolve(
            "incy://add/https%3A%2F%2Fexample.org%2Fsub%3Ftoken%3Da%252Bb%2Bc%26v%3D1"))
        assertTrue(SubscriptionImportClassifier.isSubscriptionIntent(pinned, "incy", "crypt1"))
        assertFalse(SubscriptionResolver.recognizes("incy://connect"))
    }

    @Test fun invalidOrTamperedPayloadsDoNotDecode() {
        val index = pinned.length - 10
        val tampered = pinned.replaceRange(index, index + 1, if (pinned[index] == 'A') "B" else "A")
        for (link in listOf(tampered, "incy://crypt1/AA", "incy://crypt1/!", "incy://add/file:///etc/passwd",
            "incy://import/vless://fixture", "incy://add/https://user@example.org", "incy://add/https://example.org:0/")) {
            assertNull(IncySubscriptionLink.parse(link))
        }
    }
}
