package com.niefigger.hub.subscription.http

import com.niefigger.hub.util.network.USER_AGENT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SubscriptionHttpClientTest {
    @Test fun customUserAgentIsPreservedAndBlankUsesDefault() {
        assertEquals(USER_AGENT, SubscriptionHttpClient.effectiveUserAgent(""))
        assertEquals(USER_AGENT, SubscriptionHttpClient.effectiveUserAgent("  "))
        assertEquals("FixtureClient/1.0", SubscriptionHttpClient.effectiveUserAgent("FixtureClient/1.0"))
    }

    @Test fun responseHeadersStayLazyAndBodyIsNotRendered() {
        val reads = mutableListOf<String>()
        val response = SubscriptionHttpResponse("fixture-secret-body") { name ->
            reads.add(name)
            "fixture-value"
        }
        assertEquals("fixture-secret-body", response.body)
        assertEquals(emptyList<String>(), reads)
        assertFalse(response.toString().contains(response.body))
        assertEquals("fixture-value", response.header("Subscription-Userinfo"))
        assertEquals(listOf("Subscription-Userinfo"), reads)
    }
}
