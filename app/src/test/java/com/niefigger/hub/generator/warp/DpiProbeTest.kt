package com.niefigger.hub.generator.warp

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DpiProbeTest {
    @Test fun acceptsOnlyExpectedApiStatuses() {
        for (code in 100..599) {
            assertEquals("HTTP $code", code in 200..299 || code == 404 || code == 405,
                DpiProbe.acceptableStatus(code))
        }
    }

    @Test fun statusOnlyPathRejectsPlainHttpAndMutationsBeforeDispatch() {
        var dispatched = false
        val builder = WarpApi.clientBuilder().addInterceptor {
            dispatched = true
            throw AssertionError("unexpected request")
        }
        for (request in listOf(
            okhttp3.Request.Builder().url("http://example.invalid").build(),
            WarpApi.buildRequest("POST", "reg", null, null),
            WarpApi.buildRequest("PATCH", "reg/device", null, null)
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                DpiProbe.status(RegistrationCalls(), builder, request, WarpRateLimit())
            }
            assertFalse(dispatched)
        }
    }

    @Test fun requiresTwoSuccessfulProbes() {
        val attempts = mutableListOf<Int>()
        assertTrue(DpiProbe.repeat({}) { attempts += it; true })
        assertEquals(listOf(1, 2), attempts)
        attempts.clear()
        assertFalse(DpiProbe.repeat({}) { attempts += it; it != 2 })
        assertEquals(listOf(1, 2), attempts)
        attempts.clear()
        assertFalse(DpiProbe.repeat({}) { attempts += it; false })
        assertEquals(listOf(1), attempts)
    }

    @Test fun cancellationStopsBeforeSecondProbeEvenIfFirstFailed() {
        for (result in listOf(true, false)) {
            var cancelled = false
            var attempts = 0
            assertThrows(CancellationException::class.java) {
                DpiProbe.repeat({ if (cancelled) throw CancellationException() }) {
                    attempts++
                    cancelled = true
                    result
                }
            }
            assertEquals(1, attempts)
        }
    }

    @Test fun truncatedBodyCannotPassPreflight() {
        var attempts = 0
        assertThrows(IOException::class.java) {
            DpiProbe.repeat({}) {
                attempts++
                DpiResponse.readStream(ByteArrayInputStream(byteArrayOf(1, 2)), 5) {}
                true
            }
        }
        assertEquals(1, attempts)
    }

    @Test fun completeBodiesRespectDecodedSizeLimit() {
        val bytes = "test".toByteArray()
        assertArrayEquals(bytes, DpiResponse.readStream(ByteArrayInputStream(bytes), -1) {})
        assertThrows(IOException::class.java) {
            DpiResponse.readStream(ByteArrayInputStream(ByteArray(0)), 2L * 1024 * 1024 + 1) {}
        }
        assertThrows(IOException::class.java) {
            DpiResponse.readStream(ByteArrayInputStream(ByteArray(2 * 1024 * 1024 + 1)), -1) {}
        }
    }
    @Test fun probeDrainsWithoutRetainingBodyAndEnforcesLimits() {
        val bytes = ByteArray(2 * 1024 * 1024)
        assertEquals(bytes.size, DpiResponse.drainStream(ByteArrayInputStream(bytes), -1) {})
        assertThrows(IOException::class.java) {
            DpiResponse.drainStream(ByteArrayInputStream(bytes), bytes.size.toLong() + 1) {}
        }
        assertThrows(IOException::class.java) {
            DpiResponse.drainStream(ByteArrayInputStream(ByteArray(1)), 2) {}
        }
        assertThrows(IOException::class.java) {
            DpiResponse.drainStream(ByteArrayInputStream(ByteArray(bytes.size + 1)), -1) {}
        }
    }

    @Test fun nonProgressingInputCannotSpinForever() {
        val input = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertThrows(IOException::class.java) { DpiResponse.drainStream(input, -1) {} }
    }
}
