package com.niefigger.hub.generator.warp

import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Code
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Phase
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Step
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

// Application interceptor never calls proceed(). No DNS or Cloudflare accounts.
internal class MasqueApiFixture {
    val methods = mutableListOf<String>()
    val hosts = mutableListOf<String>()
    val limit = WarpRateLimit()
    val peer = MasqueKeys.generate().publicKeyDer
    val registration = """{"id":"device-secret","token":"bearer-secret"}"""
    val enrollment = """{"config":{"interface":{"addresses":{"v4":"172.16.0.2","v6":"2001:db8::1"}},"peers":[{"public_key":"$peer","endpoint":{"v4":"162.159.198.2:443","ports":[443]}}]}}"""
    var reply: (Request) -> Response = ::success
    val client: OkHttpClient = WarpApi.clientBuilder().addInterceptor { chain ->
        val request = chain.request()
        methods += request.method
        hosts += request.url.host
        assertEquals("https", request.url.scheme)
        assertTrue(request.url.host in WarpApiHosts.ordered)
        assertEquals("a-7.21-0721", request.header("CF-Client-Version"))
        assertEquals("okhttp/3.12.1", request.header("User-Agent"))
        assertEquals(if (request.method == "PATCH") "/v0a2158/reg/device-secret" else "/v0a2158/reg",
            request.url.encodedPath)
        if (request.method != "GET") assertTrue(requireNotNull(request.body).isOneShot())
        if (request.method == "PATCH") {
            assertEquals("Bearer bearer-secret", request.header("Authorization"))
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            assertEquals("masque", body.getString("tunnel_type"))
            assertEquals("secp256r1", body.getString("key_type"))
        } else assertNull(request.header("Authorization"))
        reply(request)
    }.build()

    fun response(request: Request, code: Int, body: ResponseBody = "response-secret".toResponseBody()) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("server-secret")
            .header("Retry-After", "60").body(body).build()

    fun success(request: Request) = when (request.method) {
        "GET" -> response(request, 405)
        "POST" -> response(request, 200, registration.toResponseBody())
        else -> response(request, 200, enrollment.toResponseBody())
    }

    suspend fun register(connection: WarpApi.Connection) =
        WarpApi.registerMasque(connection, 10808, client, limit)
}

class MasqueApiReliabilityTest {
    private fun failure(api: MasqueApiFixture, connection: WarpApi.Connection = WarpApi.Connection.Direct):
        WarpRegistrationTrace.Event = runBlocking {
        val trace = WarpRegistrationTrace()
        val error = runCatching { withContext(trace) { api.register(connection) } }.exceptionOrNull()
        assertTrue(error is Exception)
        val events = trace.events
        val lines = events.joinToString { it.fields() }
        for (secret in listOf("secret", "Authorization", "/reg/", api.peer)) assertFalse(lines.contains(secret))
        assertTrue(events.all { it.fields().length < 300 })
        events.last()
    }

    @Test fun directAndProxyPinOneHostAndAcceptExplicitPort() = runBlocking {
        for (route in listOf(WarpApi.Connection.Direct, WarpApi.Connection.LocalProxy)) {
            val api = MasqueApiFixture()
            val trace = WarpRegistrationTrace()
            val account = withContext(trace) { api.register(route) }
            assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
            assertEquals(listOf(WarpApiHosts.ordered.first()), api.hosts.distinct())
            assertEquals(443, account.port)
            assertEquals("162.159.198.2", account.server)
            assertEquals(api.peer, account.serverPublicKeyDer)
            assertEquals(listOf(Step.GET, Step.POST, Step.PATCH), trace.events.map { it.step })
            assertTrue(trace.events.all { it.code == null && it.status != null })
            val expected = if (route == WarpApi.Connection.Direct) "DIRECT" else "LOCAL_PROXY"
            assertTrue(trace.events.all { it.route.name == expected })
            val raw = trace.events.joinToString { it.fields() }
            assertFalse(raw.contains(account.privateKeyDer) || raw.contains("secret") || raw.contains(api.peer))
        }
    }

    @Test fun dnsFailureCanSelectSecondHostOnlyBeforePost() = runBlocking {
        val api = MasqueApiFixture()
        api.reply = {
            if (api.methods.size == 1) throw UnknownHostException("dns-secret")
            api.success(it)
        }
        val trace = WarpRegistrationTrace()
        withContext(trace) { api.register(WarpApi.Connection.Direct) }
        assertEquals(listOf("GET", "GET", "POST", "PATCH"), api.methods)
        assertEquals(WarpApiHosts.ordered + List(2) { WarpApiHosts.ordered.last() }, api.hosts)
        assertEquals(Code.DNS, trace.events.first().code)
        assertNull(trace.events.last().code)
    }

    @Test fun httpFailuresAreTerminalAtEachStepAnd429BlocksNextOperation() {
        for (step in listOf(Step.GET, Step.POST, Step.PATCH)) {
            for (status in listOf(400, 403, 429, 500, 503)) {
                val api = MasqueApiFixture()
                api.reply = { if (it.method == step.name) api.response(it, status) else api.success(it) }
                val event = failure(api)
                assertEquals(step, event.step)
                assertEquals(status, event.status)
                assertEquals(Phase.HTTP, event.phase)
                assertEquals(if (status == 429) Code.RATE_LIMIT else Code.HTTP, event.code)
                assertEquals(listOf("GET", "POST", "PATCH").take(step.ordinal), api.methods)
                if (status == 429) {
                    val previous = api.methods.size
                    assertNotNull(event.retryAt)
                    val limited = failure(api, WarpApi.Connection.LocalProxy)
                    assertEquals(Phase.COOLDOWN, limited.phase)
                    assertEquals(Code.RATE_LIMIT, limited.code)
                    assertEquals(previous, api.methods.size)
                }
            }
        }
    }

    @Test fun preflightTimeoutAndTlsFailuresDoNotBecomeOther() {
        val api = MasqueApiFixture()
        api.reply = { throw SocketTimeoutException("token-secret") }
        val timeout = failure(api)
        assertEquals(Code.TIMEOUT, timeout.code)
        assertEquals(Step.GET, timeout.step)
        assertEquals(WarpApiHosts.ordered, api.hosts)
        assertEquals(WarpApiHosts.ordered.last(), timeout.host)
        val rejected = MasqueApiFixture()
        rejected.reply = { throw SSLHandshakeException("tls-secret") }
        assertEquals(Code.TLS, failure(rejected).code)
        assertEquals(listOf("GET"), rejected.methods)
    }

    @Test fun postResultMayBeAmbiguousNeverReplayOrSwitchHost() {
        for (cause in listOf(SocketTimeoutException("secret"), IOException("Bearer secret"))) {
            val api = MasqueApiFixture()
            api.reply = { if (it.method == "POST") throw cause else api.success(it) }
            val error = failure(api)
            assertEquals(Step.POST, error.step)
            assertEquals(if (cause is SocketTimeoutException) Code.TIMEOUT else Code.NETWORK, error.code)
            assertEquals(listOf("GET", "POST"), api.methods)
            assertEquals(1, api.hosts.distinct().size)
        }
    }

    @Test fun onlyTransientPatchFailureBeforeResponseMayRetryOnce() = runBlocking {
        val api = MasqueApiFixture()
        api.reply = { if (api.methods.size == 3) throw IOException("secret") else api.success(it) }
        val trace = WarpRegistrationTrace()
        withContext(trace) { api.register(WarpApi.Connection.Direct) }
        assertEquals(listOf("GET", "POST", "PATCH", "PATCH"), api.methods)
        assertEquals(Code.NETWORK, trace.events[2].code)
        assertNull(trace.events.last().code)
        assertEquals(1, api.hosts.distinct().size)
    }

    @Test fun preflightClosesWithoutReadingWhileMutationTimeoutsAreTerminal() {
        for (step in listOf(Step.GET, Step.POST, Step.PATCH)) {
            val api = MasqueApiFixture()
            var closed = false
            var reads = 0
            val bodyTimeout = Timeout()
            val stream = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    reads++
                    throw SocketTimeoutException("secret")
                }
                override fun timeout() = bodyTimeout
                override fun close() { closed = true }
            }.buffer()
            val body = object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = -1L
                override fun source() = stream
            }
            api.reply = { if (it.method == step.name) api.response(it, if (step == Step.GET) 405 else 200, body)
                          else api.success(it) }
            if (step == Step.GET) {
                runBlocking { api.register(WarpApi.Connection.Direct) }
                assertEquals(0, reads)
                assertTrue(bodyTimeout.hasDeadline())
                assertTrue(bodyTimeout.deadlineNanoTime() - System.nanoTime() <= 0)
                assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
            } else {
                val event = failure(api)
                assertEquals(step, event.step)
                assertEquals(200, event.status)
                assertEquals(Phase.READ, event.phase)
                assertEquals(Code.TIMEOUT, event.code)
                assertEquals(1, reads)
                assertFalse(bodyTimeout.hasDeadline())
                assertEquals(1, api.methods.count { it == step.name })
            }
            assertTrue(closed)
        }
    }

    @Test fun incompleteHttpBodyIsDistinctFromJsonAndDoesNotReplayPatch() {
        for (step in listOf(Step.POST, Step.PATCH)) {
            val api = MasqueApiFixture()
            val broken = object : ResponseBody() {
                private val input = Buffer().writeUtf8("secret")
                override fun contentType() = null
                override fun contentLength() = 100L
                override fun source() = input
            }
            api.reply = { if (it.method == step.name) api.response(it, 200, broken) else api.success(it) }
            val event = failure(api)
            assertEquals(step, event.step)
            assertEquals(Code.INCOMPLETE_RESPONSE, event.code)
            assertEquals(Phase.READ, event.phase)
            assertEquals(200, event.status)
            assertEquals(1, api.methods.count { it == step.name })
        }
    }

    @Test fun incompleteJsonCredentialsAndServerParametersAreDistinguished() {
        for ((body, code) in listOf(
            """{"token":"secret","id":""" to Code.INVALID_JSON,
            """{"id":"secret"}""" to Code.INVALID_CREDENTIALS,
            """{"success":false,"errors":["secret"]}""" to Code.API_REJECTED,
            """{"id":"device-secret","token":"bearer-secret"} trailing""" to Code.INVALID_JSON
        )) {
            val api = MasqueApiFixture()
            api.reply = { if (it.method == "POST") api.response(it, 200, body.toResponseBody()) else api.success(it) }
            assertEquals(code, failure(api).code)
            assertEquals(listOf("GET", "POST"), api.methods)
        }
        val api = MasqueApiFixture()
        for ((body, code) in listOf(
            "{}" to Code.INVALID_CONFIG,
            api.enrollment.replace(":443", ":8443") to Code.INVALID_ENDPOINT,
            api.enrollment.replace(":443", ":65536") to Code.INVALID_ENDPOINT,
            api.enrollment.replace(":443", ":443:0") to Code.INVALID_ENDPOINT,
            api.enrollment.replace("172.16.0.2", "bad") to Code.INVALID_ADDRESSES,
            api.enrollment.replace(api.peer, "secret") to Code.INVALID_PUBLIC_KEY
        )) {
            api.reply = { if (it.method == "PATCH") api.response(it, 200, body.toResponseBody()) else api.success(it) }
            val event = failure(api)
            assertEquals(Step.PATCH, event.step)
            assertEquals(code, event.code)
        }
    }

    @Test fun negotiatedH2StopsOnPartial200WithoutSwitchingHostOrProtocol() = runBlocking {
        val api = MasqueApiFixture()
        val prefix = api.registration.toByteArray()
        api.reply = { request ->
            if (request.method == "GET") api.success(request).newBuilder().protocol(Protocol.HTTP_2).build()
            else {
                val body = object : ResponseBody() {
                    val bytes = object : Source {
                        var sent = false
                        override fun read(sink: Buffer, byteCount: Long): Long {
                            if (sent) throw SocketTimeoutException("token-secret")
                            sent = true
                            sink.write(prefix)
                            return prefix.size.toLong()
                        }
                        override fun timeout() = Timeout.NONE
                        override fun close() = Unit
                    }.buffer()
                    override fun contentType() = null
                    override fun contentLength() = -1L
                    override fun source() = bytes
                }
                api.response(request, 200, body).newBuilder().protocol(Protocol.HTTP_2).build()
            }
        }
        val trace = WarpRegistrationTrace()
        assertTrue(runCatching {
            withContext(trace + WarpRegistrationHttp.NEGOTIATE) { api.register(WarpApi.Connection.Direct) }
        }.isFailure)
        val event = trace.events.last()
        assertEquals(Code.TIMEOUT, event.code)
        assertEquals(Protocol.HTTP_2, event.apiHttp)
        assertTrue(event.fields().contains("api_http=h2 expected_bytes=unknown received_bytes=${prefix.size}"))
        assertFalse(event.fields().contains("secret"))
        assertEquals(listOf("GET", "POST"), api.methods)
        assertEquals(1, api.hosts.distinct().size)
    }

    @Test fun cancellationClosesActiveCallAndPreventsPatch() = runBlocking {
        val api = MasqueApiFixture()
        val entered = CompletableDeferred<Unit>()
        api.reply = { request -> api.success(request) }
        val client = api.client.newBuilder().apply {
            interceptors().clear()
            addInterceptor { chain ->
                if (chain.request().method == "POST") {
                    entered.complete(Unit)
                    val deadline = System.nanoTime() + 5_000_000_000L
                    while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(2)
                    check(chain.call().isCanceled())
                    throw IOException("cancelled")
                }
                check(chain.request().method == "GET")
                api.success(chain.request())
            }
        }.build()
        val trace = WarpRegistrationTrace()
        val job = launch(trace) { WarpApi.registerMasque(WarpApi.Connection.Direct, baseClient = client) }
        withTimeout(5000) { entered.await(); job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertEquals(Code.CANCELLED, trace.events.last().code)
        assertEquals(0, client.dispatcher.runningCallsCount())
    }
}
