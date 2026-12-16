package com.niefigger.hub.generator.warp

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class WarpApiHostsTest {
    @Test fun prefersDevicesHostAndFallsBackOnlyOnIoFailure() {
        val visited = mutableListOf<String>()
        val selected = WarpApiHosts.select({}, {}) {
            visited += it
            if (visited.size == 1) throw SocketTimeoutException()
        }
        assertEquals(WarpApiHosts.ordered, visited)
        assertEquals("api.cloudflareclient.com", selected)
        assertEquals("api.devices.cloudflare.com", WarpApiHosts.select({}, {}) {})
    }

    @Test fun terminalFailuresNeverSwitchHost() {
        for (failure in listOf(IllegalStateException("HTTP 403"), WarpRateLimited(60000),
            SSLHandshakeException("certificate"), javax.net.ssl.SSLPeerUnverifiedException("peer"), CancellationException())) {
            var attempts = 0
            val thrown = runCatching {
                WarpApiHosts.select({}, {}) { attempts++; throw failure }
            }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(1, attempts)
        }
    }

    @Test fun allUnavailableAndCancellation() {
        var attempts = 0
        assertThrows(WarpApiHosts.PreflightUnavailable::class.java) {
            WarpApiHosts.select({}, {}) { attempts++; throw SocketTimeoutException() }
        }
        assertEquals(2, attempts)
        attempts = 0
        assertThrows(CancellationException::class.java) {
            WarpApiHosts.select({ if (attempts > 0) throw CancellationException() }, {}) {
                attempts++
                throw SocketTimeoutException()
            }
        }
        assertEquals(1, attempts)
    }

    @Test fun splitRoundRunsOnlyAfterBothPlainHostsFailAndOnlyForTlsFailures() {
        val events = mutableListOf<String>()
        val route = WarpApiHosts.selectRoute({}, {}, { host ->
            events += "plain:$host"
            if (host == WarpApiHosts.ordered.first())
                throw WarpApiHosts.TlsProbeFailure(SocketTimeoutException())
            throw SocketTimeoutException()
        }, { host -> events += "split:$host" })
        assertEquals(WarpApiHosts.Route(WarpApiHosts.ordered.first(), true), route)
        assertEquals(listOf("plain:${WarpApiHosts.ordered[0]}", "plain:${WarpApiHosts.ordered[1]}",
            "split:${WarpApiHosts.ordered[0]}"), events)
    }

    @Test fun plainSuccessAndHttpErrorsNeverEnterSplitRound() {
        val route = WarpApiHosts.selectRoute({}, {}, { host ->
            if (host == WarpApiHosts.ordered.first())
                throw WarpApiHosts.TlsProbeFailure(SocketTimeoutException())
        }, { fail("Unexpected split") })
        assertFalse(route.split)
        assertEquals(WarpApiHosts.ordered[1], route.host)
        assertThrows(IllegalStateException::class.java) {
            WarpApiHosts.selectRoute({}, {}, { throw IllegalStateException("HTTP 429") },
                { fail("Unexpected split") })
        }
    }

    @Test fun modernRequestUsesAllowedHostAndOneShotPost() {
        for (host in WarpApiHosts.ordered) {
            val request = WarpApi.buildModernRequest(host, "POST", "reg", org.json.JSONObject(), null)
            assertEquals(host, request.url.host)
            assertEquals("/v0a2158/reg", request.url.encodedPath)
            assertEquals("a-7.21-0721", request.header("CF-Client-Version"))
            assertTrue(requireNotNull(request.body).isOneShot())
        }
        assertThrows(IllegalArgumentException::class.java) {
            WarpApi.buildModernRequest("example.org", "GET", "reg", null, null)
        }
    }
}
