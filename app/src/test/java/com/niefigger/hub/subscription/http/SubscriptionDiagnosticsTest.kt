package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.error.SubscriptionError
import org.junit.Assert.*
import org.junit.Test

class SubscriptionDiagnosticsTest {
    @Test fun responseNeverRendersSensitiveValues() {
        val secret = "fixture-token-DO-NOT-LOG"
        val response = SubscriptionHttpResponse(secret) { header ->
            if (header == "Content-Type") "text/plain; token=$secret" else secret
        }
        val log = SubscriptionDiagnostics.response(response)
        assertFalse(log.contains(secret))
        assertTrue(log.contains("chars=${secret.length}"))
        assertTrue(log.contains("media=text"))
        assertTrue(log.contains("usageHeader=true"))
        assertTrue(log.contains("titleHeader=true"))
    }

    @Test fun unrecognizedMediaTypeCannotInjectLogText() {
        val log = SubscriptionDiagnostics.response(SubscriptionHttpResponse("") {
            "unknown\nsecret"
        })
        assertTrue(log.contains("media=other"))
        assertFalse(log.contains("secret"))
    }

    @Test fun structureReportsOnlyFixedLabelsAndHeaderPresence() {
        val secret = "fixture-private-value"
        val body = """{"inbounds":[],"outbounds":[{"protocol":"vless","tag":"$secret"}],
            "routing":{"balancers":[{"tag":"$secret","strategy":{"type":"leastPing"}}]},"observatory":{}}"""
        val log = SubscriptionDiagnostics.structure(SubscriptionHttpResponse(body) { secret })
        assertTrue(log.contains("format=json"))
        assertTrue(log.contains("fullXray=1"))
        assertTrue(log.contains("balancers=1"))
        assertTrue(log.contains("leastPing=1"))
        assertTrue(log.contains("routingHeader=true"))
        assertFalse(log.contains(secret))
    }

    @Test fun fixedDiagnosticLabels() {
        assertEquals("Subscription request: userAgent=custom", SubscriptionDiagnostics.request(true))
        assertEquals("Subscription parsed: profiles=3 unavailableOnly=true", SubscriptionDiagnostics.parsed(3, true))
        assertEquals("Subscription transport: failure kind=ACCESS_DENIED elapsedMs=4",
            SubscriptionDiagnostics.transportFailure(SubscriptionError.ACCESS_DENIED, 4))
    }
}
