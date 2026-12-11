package com.niefigger.hub.subscription.http

import org.junit.Assert.*
import org.junit.Test

class SubscriptionUsageTest {
    @Test fun parsesCountersAndExpiry() {
        val usage = SubscriptionUsage.parse("UPLOAD=10; download=20; total=100; expire=1893456000")
        assertEquals(30L, usage.used)
        assertEquals(70L, usage.remaining)
        assertEquals(1893456000L, usage.expiresAt)
        assertEquals("upload=10; download=20; total=100; expire=1893456000", usage.encode())
    }

    @Test fun malformedFieldsAreIndependentAndOverflowIsSafe() {
        val usage = SubscriptionUsage.parse("upload=${Long.MAX_VALUE}; download=10; total=100; expire=9999999999999999999")
        assertEquals(Long.MAX_VALUE, usage.used)
        assertEquals(0L, usage.remaining)
        assertNull(usage.expiresAt)
        val malformed = SubscriptionUsage.parse("upload=1; upload=2; download=-1; total=100")
        assertNull(malformed.upload)
        assertNull(malformed.download)
        assertEquals(100L, malformed.total)
    }

    @Test fun recommendationIsSeparateAndReadOnly() {
        assertEquals(24, SubscriptionUsage.recommendedHours("24"))
        for (input in listOf("0", "-1", "8761", "2.5", "999999999999"))
            assertNull(SubscriptionUsage.recommendedHours(input))
        val provider = SubscriptionUsage.parse("total=100; nf-recommended-hours=1")
        assertNull(provider.recommendedHours)
        val stored = SubscriptionUsage.parse(provider.encode(24), allowLocalRecommendation = true)
        assertEquals(24, stored.recommendedHours)
        assertEquals(100L, stored.total)
    }
}
