package com.niefigger.hub.generator.warp

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.*
import org.junit.Test

class WarpRequestPolicyTest {
    @Test fun postAndGetAreNeverRetried() {
        for (method in listOf("POST", "GET")) {
            var attempts = 0
            assertThrows(IOException::class.java) {
                WarpRequestPolicy.execute(method, {}, {}) {
                    attempts++
                    throw IOException("transport failed")
                }
            }
            assertEquals(1, attempts)
        }
    }

    @Test fun patchRetriesOnlyOnce() {
        var attempts = 0
        var retries = 0
        val result = WarpRequestPolicy.execute("PATCH", {}, {}, { retries++ }) {
            if (++attempts == 1) throw SocketTimeoutException()
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(2, attempts)
        assertEquals(1, retries)
        attempts = 0
        assertThrows(IOException::class.java) {
            WarpRequestPolicy.execute("PATCH", {}, {}) {
                attempts++
                throw IOException("failure")
            }
        }
        assertEquals(2, attempts)
    }

    @Test fun httpRateLimitAndCertificateFailuresAreNotRetried() {
        for (failure in listOf(IllegalStateException("HTTP 403"), WarpRateLimited(60000),
            SSLPeerUnverifiedException("invalid peer"), SSLHandshakeException("TLS failed"))) {
            var attempts = 0
            val thrown = runCatching {
                WarpRequestPolicy.execute("PATCH", {}, {}) {
                    attempts++
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(1, attempts)
        }
    }

    @Test fun cancellationOrCooldownPreventsRetry() {
        for (cancel in listOf(true, false)) {
            var attempts = 0
            val failure = runCatching {
                WarpRequestPolicy.execute("PATCH",
                    { if (cancel && attempts > 0) throw CancellationException() },
                    { if (!cancel && attempts > 0) throw WarpRateLimited(60000) }) {
                    attempts++
                    throw IOException("timeout")
                }
            }.exceptionOrNull()
            assertTrue(if (cancel) failure is CancellationException else failure is WarpRateLimited)
            assertEquals(1, attempts)
        }
    }

    @Test fun cancellationAfterResponseDoesNotReturnResult() {
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            WarpRequestPolicy.execute("PATCH", { if (cancelled) throw CancellationException() }, {}) {
                cancelled = true
                "result"
            }
        }
    }
}
