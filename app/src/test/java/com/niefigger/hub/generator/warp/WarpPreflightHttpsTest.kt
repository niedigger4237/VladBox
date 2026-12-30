package com.niefigger.hub.generator.warp

import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Code
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Phase
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Step
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.*
import org.junit.Test

/** Real OkHttp exchanges. Only the test interceptor rewrites the destination.
 * No external DNS, fixed port, stored signing material or permissive TLS verifier. */
class WarpPreflightHttpsTest {
    companion object {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val tls by lazy {
            val folder = Files.createTempDirectory("warp-preflight").toFile()
            val file = File(folder, "loop.p12")
            try {
                val password = java.util.UUID.randomUUID().toString()
                val keytool = File(System.getProperty("java.home"), "bin/keytool")
                val process = ProcessBuilder(keytool.path, "-genkeypair", "-alias", "loop",
                    "-dname", "CN=localhost", "-ext", "SAN=IP:127.0.0.1", "-keyalg", "EC",
                    "-validity", "1", "-storetype", "PKCS12", "-keystore", file.path,
                    "-storepass", password, "-noprompt").redirectErrorStream(true).start()
                try {
                    check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0)
                } finally {
                    process.inputStream.close()
                    if (process.isAlive) process.destroyForcibly()
                }
                val store = KeyStore.getInstance("PKCS12")
                file.inputStream().use { store.load(it, password.toCharArray()) }
                val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                keys.init(store, password.toCharArray())
                val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                trust.init(store)
                SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trust.trustManagers, null) } to
                    (trust.trustManagers.single() as X509TrustManager)
            } finally {
                file.delete()
                folder.delete()
            }
        }
    }

    private enum class Post {
        FIXED, GZIP, CHUNKED, CHUNKED_GZIP, EMPTY_STALL, PARTIAL_STALL, UNFINISHED_CHUNK,
        TRUNCATED, CORRUPT_GZIP, AMBIGUOUS_LENGTH, TRAILING_JSON, CANCEL, GZIP_778, GZIP_OPEN, PATCH_TIMEOUT
    }

    private class Api(val status: Int, val masque: Boolean = false, trusted: Boolean = true,
                      val holdHeaders: Boolean = false, val losePost: Boolean = false,
                      val silent: Boolean = false, val post: Post = Post.FIXED) : AutoCloseable {
        private val listener = ServerSocket(0, 8, loopback)
        private val executor = Executors.newSingleThreadExecutor()
        val methods = CopyOnWriteArrayList<String>()
        val closed = CompletableDeferred<Long>()
        val arrived = CompletableDeferred<Unit>()
        val postStarted = CompletableDeferred<Unit>()
        val postClosed = CompletableDeferred<Unit>()
        var sent = 0
        var declared = 0
        var plain = 0
        val resumePeer = CountDownLatch(1)
        val trace = WarpRegistrationTrace()
        val limits = WarpRateLimit()
        private val peer = if (masque) MasqueKeys.generate().publicKeyDer else Base64.toBase64String(ByteArray(32) { 7 })
        val client: OkHttpClient = WarpApi.clientBuilder().apply {
            if (post in setOf(Post.EMPTY_STALL, Post.PARTIAL_STALL, Post.UNFINISHED_CHUNK,
                    Post.GZIP_OPEN, Post.PATCH_TIMEOUT))
                readTimeout(800, TimeUnit.MILLISECONDS)
            if (trusted) sslSocketFactory(tls.first.socketFactory, tls.second)
            addInterceptor { chain ->
                val request = chain.request()
                check(request.url.host in WarpApiHosts.ordered)
                val url = request.url.newBuilder().host("127.0.0.1").port(listener.localPort).build()
                chain.proceed(request.newBuilder().url(url).build())
            }
        }.build()
        private val server = executor.submit {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { tcp ->
                        // Supply the known loopback peer name when layering TLS.
                        // Conscrypt 2.5.2 otherwise tries to recover it by reflecting
                        // into java.net on the JDK 17 Robolectric test worker.
                        val socket = tls.first.socketFactory.createSocket(tcp, "localhost", tcp.port, true)
                        (socket as SSLSocket).use {
                            it.useClientMode = false
                            serve(it)
                        }
                    }
                } catch (e: IOException) {
                    if (!listener.isClosed && trusted) throw e
                }
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 8000
            val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val output = socket.getOutputStream()
            fun send(message: String) {
                output.write(message.toByteArray(Charsets.US_ASCII))
                output.flush()
            }
            val request = input.readLine() ?: return
            val method = request.substringBefore(' ')
            var length = 0
            while (true) {
                val line = input.readLine() ?: return
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
            }
            if (method != "GET") check(length > 0)
            repeat(length) { check(input.read() != -1) }
            methods += method
            if (method == "GET") {
                if (!holdHeaders) send("HTTP/1.1 $status Test\r\nRetry-After: 90\r\nContent-Length: 4\r\n\r\n")
                val start = System.nanoTime()
                arrived.complete(Unit)
                // A silent TLS peer does not read or acknowledge close_notify.
                if (silent) resumePeer.await(4, TimeUnit.SECONDS)
                // This worker cannot serve POST until the preflight socket is released.
                if (status == 405) socket.soTimeout = 3000
                try {
                    check(input.read() == -1)
                } catch (e: SocketTimeoutException) {
                    if (status == 405) send("late")
                    throw AssertionError("Client waited for preflight body", e)
                } catch (_: IOException) {
                    // TCP reset also releases the exchange.
                }
                closed.complete(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
                return
            }
            if (method == "POST" && losePost) return
            val config = """{"interface":{"addresses":{"v4":"192.0.2.2","v6":"2001:db8::2"}},"peers":[{"public_key":"$peer","endpoint":{"v4":"162.159.198.2:443"}}]}"""
            val raw = """{"id":"device-secret","token":"token-secret","config":$config}"""
            val body = if ("/v0i" in request) """{"result":$raw}""" else raw
            if (method == "PATCH" && post == Post.PATCH_TIMEOUT) {
                // The server consumed the mutation. Its response headers are lost.
                try {
                    check(input.read() == -1)
                } catch (e: SocketTimeoutException) {
                    throw AssertionError("Client did not close PATCH", e)
                } catch (_: IOException) { /* reset */ }
                return
            }
            if (method == "POST" && post in setOf(Post.GZIP_778, Post.GZIP_OPEN, Post.PATCH_TIMEOUT)) {
                val gzip = ByteArrayOutputStream().apply {
                    GZIPOutputStream(this).use { it.write(body.toByteArray()) }
                }.toByteArray()
                // Pad the optional gzip FEXTRA field, leaving JSON and CRC unchanged.
                val extra = ByteArray(778 - gzip.size)
                extra[0] = (extra.size - 2).toByte()
                extra[1] = ((extra.size - 2) shr 8).toByte()
                gzip[3] = 4
                send("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nTransfer-Encoding: chunked\r\n\r\n30a\r\n")
                output.write(gzip.copyOf(10) + extra + gzip.copyOfRange(10, gzip.size))
                send(if (post == Post.GZIP_OPEN) "\r\n" else "\r\n0\r\n\r\n")
                try {
                    check(input.read() == -1) { "PATCH reused the POST socket" }
                } catch (e: SocketTimeoutException) {
                    throw AssertionError("Client did not release POST", e)
                } catch (_: IOException) { /* reset */ }
                postClosed.complete(Unit)
                return
            }
            if (method != "POST" || post == Post.FIXED) {
                send("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n$body")
                return
            }
            val gzip = post in setOf(Post.GZIP, Post.CHUNKED_GZIP, Post.CORRUPT_GZIP)
            val chunks = post in setOf(Post.CHUNKED, Post.CHUNKED_GZIP, Post.UNFINISHED_CHUNK, Post.AMBIGUOUS_LENGTH)
            val json = (if (post == Post.TRAILING_JSON) body + " {" else body).toByteArray()
            val data = if (gzip) ByteArrayOutputStream().apply {
                GZIPOutputStream(this).use { it.write(json) }
            }.toByteArray() else json
            if (post == Post.CORRUPT_GZIP) data[data.lastIndex] = (data.last() + 1).toByte()
            plain = json.size
            declared = data.size
            sent = when (post) {
                Post.EMPTY_STALL -> 0
                Post.PARTIAL_STALL, Post.TRUNCATED, Post.CANCEL -> 13
                else -> data.size
            }
            // Send the entire frame in one write, including valid JSON in the
            // deliberately unterminated chunk case.
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\nConnection: close\r\n")
                if (gzip) append("Content-Encoding: gzip\r\n")
                if (chunks) append("Transfer-Encoding: chunked\r\n")
                if (!chunks || post == Post.AMBIGUOUS_LENGTH) append("Content-Length: $declared\r\n")
                append("\r\n")
                if (chunks) append("${sent.toString(16)}\r\n")
            }
            val tail = when {
                !chunks -> ""
                post == Post.UNFINISHED_CHUNK -> "\r\n"
                else -> "\r\n0\r\n\r\n"
            }
            output.write(headers.toByteArray() + data.copyOf(sent) + tail.toByteArray())
            output.flush()
            if (post in setOf(Post.EMPTY_STALL, Post.PARTIAL_STALL, Post.UNFINISHED_CHUNK, Post.CANCEL)) {
                postStarted.complete(Unit)
                try {
                    check(input.read() == -1)
                } catch (e: SocketTimeoutException) {
                    throw AssertionError("POST socket still held", e)
                } catch (_: IOException) {
                    // A reset also releases the socket.
                }
                postClosed.complete(Unit)
            }
        }

        suspend fun register() = withContext(trace) {
            if (masque) WarpApi.registerMasque(WarpApi.Connection.Direct, baseClient = client, limits = limits)
            else WarpApi.register(WarpApi.Connection.Direct, baseClient = client, limits = limits)
            Unit
        }

        override fun close() {
            listener.close()
            executor.shutdown()
            client.connectionPool.evictAll()
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
            server.get()
            assertEquals(0, client.dispatcher.runningCallsCount())
            assertEquals(0, client.connectionPool.connectionCount())
            assertFalse(trace.events.any { "secret" in it.fields() || peer in it.fields() })
        }
    }

    @Test fun acceptableHeadersReleaseWithoutBodyBeforeCreatingOneDevice() = runBlocking {
        for (masque in listOf(true, false)) for (status in listOf(404, 405, 200)) {
            Api(status, masque).use { api ->
                api.register()
                val release = withTimeout(2000) { api.closed.await() }
                val get = api.trace.events.first()
                println("masque=$masque status=$status get_ms=${get.elapsedMs} close_ms=$release")
                assertTrue(release < 2500)
                assertEquals(Step.GET, get.step)
                assertEquals(Phase.HTTP, get.phase)
                assertEquals(status, get.status)
                assertTrue(api.trace.events.all { it.code == null })
                assertEquals(if (masque) listOf("GET", "POST", "PATCH") else listOf("GET", "POST"), api.methods)
            }
        }
    }

    @Test fun silentTlsPeerCannotHoldTheProbeUntilTheReadTimeout() {
        Api(404, silent = true).use { api ->
            val session = WarpApi.RegistrationSession(RegistrationCalls(), api.trace, api.limits)
            try {
                assertTrue(session.probeLegacy(api.client))
                assertTrue(api.trace.events.single().elapsedMs < 2500)
            } finally {
                api.resumePeer.countDown()
            }
            assertEquals(listOf("GET"), api.methods)
        }
    }

    @Test fun rejectedAndLimitedStatusesCloseBeforeAnyMutation() = runBlocking {
        for (status in listOf(403, 429)) Api(status).use { api ->
            val start = System.currentTimeMillis()
            assertTrue(runCatching { api.register() }.isFailure)
            assertTrue(withTimeout(2000) { api.closed.await() } < 2500)
            assertEquals(listOf("GET"), api.methods)
            val event = api.trace.events.single()
            assertEquals(status, event.status)
            assertEquals(if (status == 429) Code.RATE_LIMIT else Code.HTTP, event.code)
            if (status == 429) {
                assertTrue(requireNotNull(event.retryAt) >= start + 90_000)
                assertThrows(WarpRateLimited::class.java) { api.limits.check() }
            }
        }
    }

    @Test fun tlsFailureAndLostPostDoNotTryAnotherRoute() = runBlocking {
        Api(404, trusted = false).use { api ->
            assertTrue(runCatching { api.register() }.isFailure)
            assertEquals(Code.TLS, api.trace.events.single().code)
            assertTrue(api.methods.isEmpty())
        }
        for (masque in listOf(false, true)) Api(404, masque, losePost = true).use { api ->
            assertTrue(runCatching { api.register() }.isFailure)
            assertEquals(listOf("GET", "POST"), api.methods)
            assertEquals(Step.POST, api.trace.events.last().step)
            assertNotNull(api.trace.events.last().code)
        }
    }

    @Test fun cancellationWhileWaitingForHeadersClosesTheSocket() = runBlocking {
        Api(404, holdHeaders = true).use { api ->
            val job = launch { api.register() }
            withTimeout(5000) {
                api.arrived.await()
                job.cancelAndJoin()
                api.closed.await()
            }
            assertEquals(listOf("GET"), api.methods)
            assertEquals(Code.CANCELLED, api.trace.events.single().code)
        }
    }

    @Test fun unreachableApiOnlyTriesTheTwoKnownHostsBeforePost() = runBlocking {
        val hosts = mutableListOf<String>()
        val client = WarpApi.clientBuilder().dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                hosts += hostname
                throw UnknownHostException("secret")
            }
        }).build()
        val trace = WarpRegistrationTrace()
        val failure = runCatching {
            withContext(trace) { WarpApi.register(WarpApi.Connection.Direct, baseClient = client, limits = WarpRateLimit()) }
        }.exceptionOrNull()
        assertTrue(failure is WarpApiHosts.PreflightUnavailable)
        assertEquals(WarpApiHosts.ordered, hosts)
        assertEquals(hosts, trace.events.map { it.host })
        assertTrue(trace.events.all { it.step == Step.GET && it.phase == Phase.DNS && it.code == Code.DNS })
        assertFalse(trace.events.any { "secret" in it.fields() })
        assertEquals(0, client.dispatcher.runningCallsCount())
    }

    @Test fun byeDpiRejectsForbiddenAndHonoursRateLimitsBeforeActivation() {
        for (status in listOf(403, 429)) Api(status).use { api ->
            val calls = RegistrationCalls()
            api.trace.prepare(WarpRegistrationTrace.Route.BYEDPI)
            val session = WarpApi.RegistrationSession(calls, api.trace, api.limits)
            fun probes() = DpiProbe.repeat(calls::checkCancelled) { session.probeLegacy(api.client) }
            if (status == 403) assertFalse(probes()) else {
                assertThrows(WarpRateLimited::class.java) { probes() }
                assertThrows(WarpRateLimited::class.java) { probes() }
            }
            assertEquals(listOf("GET"), api.methods)
            assertEquals(status, api.trace.events.single().status)
        }
    }

    @Test fun byeDpiContractKeepsBothProbesAndTheLegacyActivation() {
        Api(404).use { api ->
            val calls = RegistrationCalls()
            api.trace.prepare(WarpRegistrationTrace.Route.BYEDPI)
            val session = WarpApi.RegistrationSession(calls, api.trace, api.limits)
            assertTrue(DpiProbe.repeat(calls::checkCancelled) { session.probeLegacy(api.client) })
            session.legacy(api.client)
            api.trace.finish()
            assertEquals(listOf("GET", "GET", "POST", "PATCH"), api.methods)
            assertTrue(api.trace.events.all { it.route == WarpRegistrationTrace.Route.BYEDPI && it.code == null })
        }
    }
    @Test fun stalled200IsTerminalEvenWhenTheChunkContainsCompleteJson() = runBlocking {
        for (post in listOf(Post.EMPTY_STALL, Post.PARTIAL_STALL, Post.UNFINISHED_CHUNK)) {
            Api(404, masque = true, post = post).use { api ->
                assertTrue(runCatching { api.register() }.isFailure)
                withTimeout(3000) { api.postClosed.await() }
                assertEquals(listOf("GET", "POST"), api.methods)
                val event = api.trace.events.last()
                assertEquals(Code.TIMEOUT, event.code)
                assertEquals(Phase.READ, event.phase)
                assertEquals(200, event.status)
                assertEquals(Protocol.HTTP_1_1, event.apiHttp)
                val body = requireNotNull(event.body)
                assertEquals(api.sent.toLong(), body.received)
                if (post == Post.UNFINISHED_CHUNK) assertNull(body.expected)
                else assertEquals(api.declared.toLong(), body.expected)
                assertTrue(event.fields().contains("received_bytes=${api.sent}"))
            }
        }
    }

    @Test fun compressedAndChunkedResponsesCountContentBeforeInflation() = runBlocking {
        for (post in listOf(Post.GZIP, Post.CHUNKED, Post.CHUNKED_GZIP)) {
            Api(404, masque = true, post = post).use { api ->
                api.register()
                assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
                val events = api.trace.events
                assertTrue(events.all { it.apiHttp == Protocol.HTTP_1_1 && it.code == null })
                assertNull(events.first().body)
                val body = requireNotNull(events[1].body)
                assertEquals(api.declared.toLong(), body.received)
                assertEquals(api.plain, body.decoded)
                assertEquals(if (post == Post.CHUNKED) "identity" else "gzip", body.encoding)
                assertEquals(post != Post.GZIP, body.chunked)
                if (body.chunked) assertNull(body.expected) else assertEquals(body.expected, body.received)
                val patch = requireNotNull(events.last().body)
                assertEquals("identity", patch.encoding)
                assertEquals(patch.expected, patch.received)
            }
        }
    }

    @Test fun invalidFramingOrJsonCannotCreateWireGuardOrMasqueAccount() = runBlocking {
        for (masque in listOf(false, true)) {
            for (post in listOf(Post.TRUNCATED, Post.CORRUPT_GZIP, Post.AMBIGUOUS_LENGTH, Post.TRAILING_JSON)) {
                Api(404, masque = masque, post = post).use { api ->
                    assertTrue("masque=$masque post=$post", runCatching { api.register() }.isFailure)
                    assertEquals(listOf("GET", "POST"), api.methods)
                    val event = api.trace.events.last()
                    assertEquals(200, event.status)
                    assertEquals(if (post == Post.TRAILING_JSON) Code.INVALID_JSON else Code.INCOMPLETE_RESPONSE, event.code)
                }
            }
        }
    }

    @Test fun cancellingPartial200ReleasesSocketAndNeverRetries() = runBlocking {
        Api(404, masque = true, post = Post.CANCEL).use { api ->
            val job = launch { api.register() }
            withTimeout(5000) {
                api.postStarted.await()
                job.cancelAndJoin()
                api.postClosed.await()
            }
            assertEquals(listOf("GET", "POST"), api.methods)
            assertEquals(Code.CANCELLED, api.trace.events.last().code)
        }
    }

    @Test fun sameGzipByteCountRequiresChunkTerminatorAndPatchHasOneFreshSocket() = runBlocking {
        for (mode in listOf(Post.GZIP_778, Post.GZIP_OPEN, Post.PATCH_TIMEOUT)) {
            Api(404, masque = true, post = mode).use { api ->
                val ok = runCatching { api.register() }.isSuccess
                assertEquals(mode == Post.GZIP_778, ok)
                withTimeout(3000) { api.postClosed.await() }
                val post = api.trace.events[1]
                val data = requireNotNull(post.body)
                assertEquals(778L, data.received)
                assertEquals("gzip", data.encoding)
                assertTrue(data.chunked)
                assertNull(data.expected)
                if (mode == Post.GZIP_OPEN) {
                    assertEquals(listOf("GET", "POST"), api.methods)
                    assertEquals(Code.TIMEOUT, post.code)
                    assertEquals(Phase.READ, post.phase)
                } else {
                    assertNull(post.code)
                    assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
                    if (!ok) {
                        assertEquals(Phase.HEADERS, api.trace.events.last().phase)
                        assertEquals(Code.TIMEOUT, api.trace.events.last().code)
                    }
                }
            }
        }
    }
}
