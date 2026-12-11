package com.niefigger.hub.subscription.http

import org.junit.Assert.*
import org.junit.Test

class SubscriptionRequestOptionsTest {
    private fun options(url: String, enabled: Boolean = true, insecure: Boolean = false) =
        SubscriptionRequestOptions.build(url, "Accept: application/json", enabled, enabled, insecure,
            { scope -> SubscriptionDeviceIdentity.pseudonym("fixture-installation", scope) }, { "16" }, { "Fixture model" })

    @Test fun optInAndOriginScopedIdentity() {
        val a = options("https://example.org/sub")
        assertEquals("application/json", a["Accept"])
        assertEquals("Android", a["X-Device-OS"])
        assertEquals("Fixture model", a["X-Device-Model"])
        assertNotNull(a["X-HWID"])
        assertEquals(a["X-HWID"], options("https://EXAMPLE.org:443/other")["X-HWID"])
        assertNotEquals(a["X-HWID"], options("https://elsewhere.org/sub")["X-HWID"])
        assertFalse(a.values.contains("fixture-installation"))
        assertEquals(setOf("Accept"), options("https://example.org/sub", false).keys)
    }

    @Test fun noAdditionalHeadersOnUnverifiedTransport() {
        assertTrue(options("http://example.org/sub").isEmpty())
        assertTrue(options("https://example.org/sub", insecure = true).isEmpty())
        assertTrue(options("https://user@example.org/sub").isEmpty())
    }

    @Test fun onlyBoundedNegotiationHeadersAreAccepted() {
        assertTrue(SubscriptionRequestOptions.validHeaders("Accept: application/json\nAccept-Language: en"))
        for (value in listOf("Authorization: fixture", "X-HWID: fixture", "Accept: a\naccept: b", "Accept: a\u0000b", "Cookie: fixture"))
            assertFalse(SubscriptionRequestOptions.validHeaders(value))
    }
}
