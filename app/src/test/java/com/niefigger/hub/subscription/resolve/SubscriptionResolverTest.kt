package com.niefigger.hub.subscription.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionResolverTest {
    @Test fun ordinarySourcesArePreservedExactly() {
        for (source in listOf(
            "https://example.org/sub?token=a%2Bb+c&v=1",
            "http://example.org:8080/sub",
            "content://example.provider/document/sub%2F1",
        )) {
            assertFalse(SubscriptionResolver.isHappLink(source))
            assertEquals(source, SubscriptionResolver.resolve(source))
        }
    }

    @Test fun happSourcesUseTheExistingValidatedDecoder() {
        val url = "https://example.org/sub?token=a%2Bb+c&v=1"
        assertTrue(SubscriptionResolver.isHappLink("HAPP://add/$url"))
        assertEquals(url, SubscriptionResolver.resolve("HAPP://add/$url"))
        assertEquals(url, SubscriptionResolver.resolve(
            "happ://add/https%3A%2F%2Fexample.org%2Fsub%3Ftoken%3Da%252Bb%2Bc%26v%3D1",
        ))
        assertTrue(SubscriptionResolver.isHappLink("happ://crypt5/fixture"))
        assertFalse(SubscriptionResolver.isHappLink("https://example.org/happ://add/"))
    }
}
