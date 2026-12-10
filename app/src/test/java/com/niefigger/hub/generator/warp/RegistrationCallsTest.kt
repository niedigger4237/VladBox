package com.niefigger.hub.generator.warp

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.io.IOException

class RegistrationCallsTest {
    @Test fun cancellationPreventsRequestExecution() {
        val calls = RegistrationCalls()
        val call = OkHttpClient().newCall(Request.Builder().url("https://example.invalid/").build())
        calls.cancel()
        try {
            calls.execute(call) { fail("Cancelled call must not execute") }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertFalse(call.isExecuted())
        }
    }
    @Test fun cancellationCancelsAnActiveCall() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            throw IOException("Test transport stopped")
        }.build()
        val calls = RegistrationCalls()
        val call = client.newCall(Request.Builder().url("https://example.invalid/").build())
        val worker = Executors.newSingleThreadExecutor()
        try {
            val result = worker.submit<Boolean> {
                try {
                    calls.execute(call) { Unit }
                    false
                } catch (_: CancellationException) {
                    true
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            calls.cancel()
            assertTrue(call.isCanceled())
            release.countDown()
            assertTrue(result.get(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }
}
