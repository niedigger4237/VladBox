package com.niefigger.hub.subscription.resolve

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionImportClassifierTest {
    @Test fun explicitSubscriptionLinksAreRecognizedWithoutResolving() {
        for (link in listOf(
            "clash://install-config?url=https%3A%2F%2Fexample.org",
            "clash://install-config/?url=https%3A%2F%2Fexample.org",
            "sn://subscription?fixture",
            "happ://add/https://example.org/sub",
            "HAPP://crypt5/fixture",
        )) assertTrue(SubscriptionImportClassifier.isExplicitSubscription(link))
        for (link in listOf(
            "https://example.org/sub",
            "http://user:pass@example.org:8080",
            "sn://bundle/fixture",
            "vless://fixture",
        )) assertFalse(SubscriptionImportClassifier.isExplicitSubscription(link))
    }

    @Test fun intentAdmissionPreservesLegacySchemes() {
        assertTrue(SubscriptionImportClassifier.isSubscriptionIntent("sn://subscription", "sn", "subscription"))
        assertTrue(SubscriptionImportClassifier.isSubscriptionIntent("clash://install-config", "clash", "install-config"))
        assertTrue(SubscriptionImportClassifier.isSubscriptionIntent("happ://crypt5/fixture", "happ", "crypt5"))
        assertFalse(SubscriptionImportClassifier.isSubscriptionIntent("sn://bundle/fixture", "sn", "bundle"))
        assertFalse(SubscriptionImportClassifier.isSubscriptionIntent("https://example.org/sub", "https", "example.org"))
    }

    @Test fun httpFallbackPreservesOriginalUrlAndToken() {
        val source = "https://example.org/sub?token=a%2Bb+c&v=1"
        val wrapped = SubscriptionImportClassifier.wrapHttpCandidate(source)
        assertTrue(SubscriptionImportClassifier.isExplicitSubscription(wrapped))
        assertEquals(source, wrapped.replaceFirst("clash://", "https://").toHttpUrl().queryParameter("url"))
    }
}
