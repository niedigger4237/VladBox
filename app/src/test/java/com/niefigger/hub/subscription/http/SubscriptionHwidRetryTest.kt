package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.SubscriptionFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubscriptionHwidRetryTest {
    private fun failure(kind: SubscriptionError) = SubscriptionFailure(kind, "fixture")

    @Test fun successfulInitialResponseNeverRequestsIdentity() = runBlocking {
        val result = SubscriptionHwidRetry.load(false, { error("Retry not needed") }) {
            assertFalse(it)
            "profiles"
        }
        assertEquals("profiles", result.value)
        assertFalse(result.enabled)
    }

    @Test fun sentinelsRetryExactlyOnceWhenAuthorized() = runBlocking {
        val calls = mutableListOf<Boolean>()
        val result = SubscriptionHwidRetry.load(false, { true }) {
            calls += it
            if (!it) throw failure(SubscriptionError.UNAVAILABLE_PROFILES)
            "profiles"
        }
        assertEquals(listOf(false, true), calls)
        assertTrue(result.enabled)
        assertEquals("profiles", result.value)
    }

    @Test fun allOtherFailuresAndUnapprovedRetriesAreNotRetried() = runBlocking {
        for (kind in SubscriptionError.values()) {
            if (kind == SubscriptionError.UNAVAILABLE_PROFILES) continue
            var count = 0
            val result = runCatching {
                SubscriptionHwidRetry.load(false, { true }) { count++; throw failure(kind) }
            }
            assertEquals(kind, (result.exceptionOrNull() as SubscriptionFailure).kind)
            assertEquals(1, count)
        }
        for ((enabled, permitted) in listOf(false to false, true to true)) {
            var count = 0
            val result = runCatching {
                SubscriptionHwidRetry.load(enabled, { permitted }) { count++; throw failure(SubscriptionError.UNAVAILABLE_PROFILES) }
            }
            assertTrue(result.isFailure)
            assertEquals(1, count)
        }
    }

    @Test fun secondFailureIsFinalAndCancellationDoesNotRetry() = runBlocking {
        var count = 0
        val retry = runCatching {
            SubscriptionHwidRetry.load(false, { true }) { count++; throw failure(SubscriptionError.UNAVAILABLE_PROFILES) }
        }
        assertTrue(retry.isFailure)
        assertEquals(2, count)
        count = 0
        val cancel = runCatching {
            SubscriptionHwidRetry.load(false, { true }) { count++; throw CancellationException("fixture") }
        }
        assertTrue(cancel.exceptionOrNull() is CancellationException)
        assertEquals(1, count)
    }
}
