package com.niefigger.hub.generator.warp

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class WarpRateLimitTest {
    @Test fun retryAfterSupportsSecondsAndHttpDate() {
        val limit = WarpRateLimit()
        assertEquals(61000L, limit.retryAt("60", 1000L))
        assertEquals(1445412480000L, limit.retryAt("Wed, 21 Oct 2015 07:28:00 GMT", 1000L))
        assertNull(limit.retryAt("-1", 1000L))
        assertNull(limit.retryAt("unknown", 1000L))
        assertNull(limit.retryAt(null, 1000L))
        assertNull(limit.retryAt("999999999999999999999999", 1000L))
        assertNull(limit.retryAt("Wed, 21 Oct 2015 07:28:00 GMT extra", 1000L))
    }

    private fun limited(block: () -> Unit): Long {
        try {
            block()
            fail("Expected HTTP 429")
        } catch (e: WarpRateLimited) {
            return e.retryAtMillis
        }
        error("Unreachable")
    }

    @Test fun cooldownBlocksUntilDeadlineAndNeverShortens() {
        var now = 1000L
        val limit = WarpRateLimit { now }
        assertEquals(121000L, limited { limit.rejectIfLimited(429, "120", "POST") })
        assertEquals(121000L, limited { limit.rejectIfLimited(429, "5", "GET") })
        now = 120999L
        assertEquals(121000L, limited { limit.check() })
        now = 121000L
        limit.check()
    }

    @Test fun missingOrInvalidHeaderUsesDefaultCooldown() {
        for (header in listOf(null, "", "-1", "invalid")) {
            val limit = WarpRateLimit { 1000L }
            assertEquals(61000L, limited { limit.rejectIfLimited(429, header, "GET") })
            assertEquals(61000L, limited { limit.check() })
        }
    }

    @Test fun rateLimitStopsSelectionAndClosesSession() {
        val limit = WarpRateLimit { 1000L }
        val candidate = DpiStrategySelector.Strategy("test", emptyList())
        var opened = 0
        var closed = 0
        assertEquals(61000L, limited {
            DpiStrategySelector.withWorkingStrategy(
                listOf(candidate, candidate.copy(id = "next")), null,
                { opened++; AutoCloseable { closed++ } }, {}, { _, _, _ -> },
                { limit.rejectIfLimited(429, null, "GET"); true },
                { _, _ -> fail("Registration must not start") }
            )
        })
        assertEquals(1, opened)
        assertEquals(1, closed)
    }

    @Test fun unrelatedHttpStatusDoesNotSetCooldown() {
        val limit = WarpRateLimit { 1000L }
        for (code in listOf(200, 400, 403, 404, 500, 503)) {
            limit.rejectIfLimited(code, "120", "GET")
            limit.check()
        }
    }

    @Test fun postBodyIsNotReplayable() {
        val post = WarpApi.buildRequest("POST", "reg", JSONObject().put("key", "test"), null)
        assertTrue(requireNotNull(post.body).isOneShot())
        val patch = WarpApi.buildRequest("PATCH", "reg/test", JSONObject().put("warp_enabled", true), "test")
        assertFalse(requireNotNull(patch.body).isOneShot())
        assertNull(WarpApi.buildRequest("GET", "reg", null, null).body)
    }
}
