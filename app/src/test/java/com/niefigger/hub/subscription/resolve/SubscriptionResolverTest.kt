package com.niefigger.hub.subscription.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionResolverTest {
    @org.junit.Test fun cleartextUsesResolvedTransport() {
        org.junit.Assert.assertTrue(SubscriptionResolver.isCleartext("HTTP://example.org/sub"))
        org.junit.Assert.assertTrue(SubscriptionResolver.isCleartext("happ://add/http://example.org/sub"))
        org.junit.Assert.assertTrue(SubscriptionResolver.isCleartext("incy://add/http://example.org/sub"))
        org.junit.Assert.assertFalse(SubscriptionResolver.isCleartext("https://example.org/sub"))
        org.junit.Assert.assertFalse(SubscriptionResolver.isCleartext("happ://add/https://example.org/sub"))
        org.junit.Assert.assertFalse(SubscriptionResolver.isCleartext("content://fixture/sub"))
    }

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
