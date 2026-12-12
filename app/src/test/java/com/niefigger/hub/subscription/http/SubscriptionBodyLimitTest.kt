package com.niefigger.hub.subscription.http

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class SubscriptionBodyLimitTest {
    @Test fun exactByteLimitAndUtf8() {
        val data = "аб".toByteArray(Charsets.UTF_8)
        assertEquals("аб", SubscriptionBodyLimit.read(ByteArrayInputStream(data), data.size))
        assertTrue(runCatching { SubscriptionBodyLimit.read(ByteArrayInputStream(data), data.size - 1) }
            .exceptionOrNull() is SubscriptionBodyTooLarge)
    }

    @Test fun readsOnlyOneByteBeyondLimit() {
        val input = ByteArrayInputStream(ByteArray(100))
        assertTrue(runCatching { SubscriptionBodyLimit.read(input, 8) }.exceptionOrNull() is SubscriptionBodyTooLarge)
        assertEquals(91, input.available())
    }

    @Test fun cancellationDoesNotReturnPartialContent() {
        var calls = 0
        val input = ByteArrayInputStream(ByteArray(10000))
        val failure = runCatching {
            SubscriptionBodyLimit.read(input, 10000) {
                if (++calls == 2) throw CancellationException("fixture")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1808, input.available())
    }
}
