package com.niefigger.hub.subscription.http

import org.junit.Assert.*
import org.junit.Test

class SubscriptionDeviceDefaultsTest {
    @Test fun onlyExactVerifiedHttpsOriginIsRecommended() {
        assertTrue(SubscriptionDeviceDefaults.recommended("https://riseadd.in/fixture"))
        assertTrue(SubscriptionDeviceDefaults.recommended("https://RISEADD.IN:443/fixture"))
        for (url in listOf("http://riseadd.in/fixture", "https://riseadd.in:8443/fixture",
            "https://riseadd.in.example/fixture", "https://sub.riseadd.in/fixture",
            "https://riseadd.in@other.example/fixture", "https://user@riseadd.in/fixture",
            "https://example.org/fixture", "content://fixture", "happ://crypt5/fixture"))
            assertFalse(url, SubscriptionDeviceDefaults.recommended(url))
    }

    @Test fun newEditorSuggestionFollowsKnownOriginWithoutResettingSameOrigin() {
        val known = "https://riseadd.in/fixture"
        val unknown = "https://example.org/sub"
        assertTrue(SubscriptionDeviceDefaults.onSourceChanged("", known, false))
        assertFalse(SubscriptionDeviceDefaults.onSourceChanged(known, unknown, true))
        assertFalse(SubscriptionDeviceDefaults.onSourceChanged(known, "https://riseadd.in/other", false))
        assertFalse(SubscriptionDeviceDefaults.onSourceChanged("", unknown, false))
    }
}
