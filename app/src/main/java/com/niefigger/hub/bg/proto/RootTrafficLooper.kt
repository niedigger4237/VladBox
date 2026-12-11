package com.niefigger.hub.bg.proto

import com.niefigger.hub.service.traffic.RootTrafficSamplingPolicy
import com.niefigger.hub.service.traffic.VpnTrafficScreenState

import com.niefigger.hub.aidl.SpeedDisplayData
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.bg.root.RootProcess
import com.niefigger.hub.bg.root.RootShell
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.TAG_PROXY
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.os.SystemClock

/**
 * Root-режимы запускают ядро отдельным процессом, поэтому счётчики и проверку связи
 * берём через Clash API этого ядра (127.0.0.1:[PORT]).
 */
object RootClashApi {
    const val PORT = 9090
    private const val BASE = "http://127.0.0.1:$PORT"

    /**
     * В TProxy-режиме правила перехвата ловят и loopback-трафик приложения (соединение с 127.0.0.1:9090 висит),
     * поэтому после первой неудачи ходим к API от имени root (curl или toybox nc), его трафик не перехватывается.
     */
    @Volatile
    var viaRoot = false

    private fun rootScript(path: String, seconds: Int): String =
        "if command -v curl >/dev/null 2>&1; then curl -s -N -H ${RootShell.q("Authorization: Bearer " + ClashApiSecret.value)} -m $seconds ${RootShell.q("$BASE$path")}; else " +
            "(printf 'GET $path HTTP/1.0\\r\\nHost: 127.0.0.1\\r\\nAuthorization: Bearer ${ClashApiSecret.value}\\r\\n\\r\\n'; sleep $seconds) | nc 127.0.0.1 $PORT; fi"

    private fun rootGet(path: String, seconds: Int): String {
        // Short probes are bounded and share the existing read-only ROOT shell.
        val result = RootShell.read(rootScript(path, seconds), timeoutMs = (seconds.toLong() + 2L) * 1000L)
        val out = result.out.trim()
        if (!result.ok || out.isBlank()) error("no response from the core API")
        // nc returns the raw HTTP response, curl only the body
        return if (out.startsWith("HTTP/")) out.substringAfter("\r\n\r\n", out.substringAfter("\n\n", "")) else out
    }

    /** Задержка (мс) основного outbound до [url]; бросает исключение при ошибке. */
    fun urlTest(url: String, timeoutMs: Int): Int {
        if (viaRoot) return urlTestRoot(url, timeoutMs)
        return try {
            urlTestDirect(url, timeoutMs)
        } catch (e: java.io.IOException) {
            viaRoot = true
            urlTestRoot(url, timeoutMs)
        }
    }

    private fun urlTestRoot(url: String, timeoutMs: Int): Int {
        val path = "/proxies/$TAG_PROXY/delay?url=" + URLEncoder.encode(url, "UTF-8") + "&timeout=$timeoutMs"
        val j = JSONObject(rootGet(path, timeoutMs / 1000 + 2))
        if (!j.has("delay")) error(j.optString("message").ifBlank { "delay test failed" })
        return j.getInt("delay")
    }

    private fun urlTestDirect(url: String, timeoutMs: Int): Int {
        val u = "$BASE/proxies/$TAG_PROXY/delay?url=" + URLEncoder.encode(url, "UTF-8") + "&timeout=$timeoutMs"
        val c = URL(u).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer " + ClashApiSecret.value)
            c.connectTimeout = 3000
            c.readTimeout = timeoutMs + 3000
            val body = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (c.responseCode !in 200..299) {
                val msg = runCatching { JSONObject(body).optString("message") }.getOrNull()
                error(if (msg.isNullOrBlank()) "HTTP ${c.responseCode}" else msg)
            }
            return JSONObject(body).getInt("delay")
        } finally {
            c.disconnect()
        }
    }

    // HttpURLConnection.disconnect can wait for an active reader. Never
    // create a new JVM thread for every pause/resume; excess close requests
    // rely on the reader's own finally/read timeout instead.
    private val closeExecutor by lazy {
        ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(1),
            { task -> Thread(task, "root-traffic-close").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy()).apply { allowCoreThreadTimeOut(true) }
    }

    /** Поток {"up":N,"down":M} раз в секунду (байт/с); [onSample] вызывается на каждую строку. */
    internal class TrafficStream {
        private val connection = AtomicReference<HttpURLConnection?>()
        private val process = AtomicReference<Process?>()
        @Volatile private var stopped = false

        fun checkActive() {
            if (stopped) throw CancellationException("ROOT traffic stream closed")
        }

        fun attach(c: HttpURLConnection) {
            connection.set(c)
            if (stopped) {
                connection.compareAndSet(c, null)
                c.disconnect()
                checkActive()
            }
        }

        fun attach(p: Process) {
            process.set(p)
            if (stopped) {
                process.compareAndSet(p, null)
                RootProcess.destroy(p)
                checkActive()
            }
        }

        fun detach(c: HttpURLConnection) { connection.compareAndSet(c, null) }
        fun detach(p: Process) { process.compareAndSet(p, null) }

        fun close() {
            stopped = true
            runCatching { process.getAndSet(null)?.let(RootProcess::destroy) }
            // HttpURLConnection.disconnect may block on a concurrent read.
            // Never run it on the Android UI thread.
            connection.getAndSet(null)?.let { c ->
                // If the process is already resource constrained, the
                // existing reader will still close the socket in finally.
                runCatching { closeExecutor.execute { runCatching { c.disconnect() } } }
            }
        }
    }

    internal data class TrafficSample(val up: Long, val down: Long, val uploadTotal: Long?, val downloadTotal: Long?) {
        val hasTotals get() = uploadTotal != null && downloadTotal != null
    }

    private fun parseTraffic(line: String): TrafficSample {
        val j = JSONObject(line)
        return TrafficSample(j.getLong("up").coerceAtLeast(0L), j.getLong("down").coerceAtLeast(0L),
            j.optLong("uploadTotal", -1L).takeIf { it >= 0L },
            j.optLong("downloadTotal", -1L).takeIf { it >= 0L })
    }

    internal fun streamTraffic(handle: TrafficStream, onSample: (TrafficSample) -> Unit) {
        handle.checkActive()
        if (!viaRoot) {
            try {
                streamTrafficDirect(handle, onSample)
                return
            } catch (e: java.io.IOException) {
                handle.checkActive()
                if (e is java.net.SocketTimeoutException && !e.message.orEmpty().contains("connect")) throw e
                viaRoot = true
            }
        }
        handle.checkActive()
        val p = ProcessBuilder("su", "-c",
            "exec timeout -k 1s 300s sh -c " + RootShell.q(rootScript("/traffic", 300)))
            .redirectErrorStream(true).start()
        try {
            handle.attach(p)
            p.inputStream.bufferedReader().use { r ->
                while (true) {
                    handle.checkActive()
                    val line = r.readLine() ?: break
                    handle.checkActive()
                    if (!line.startsWith("{")) continue
                    onSample(parseTraffic(line))
                }
            }
        } finally {
            handle.detach(p)
            runCatching { RootProcess.destroy(p) }
            runCatching { p.inputStream.close() }
            runCatching { p.outputStream.close() }
            runCatching { p.errorStream.close() }
        }
    }

    private fun streamTrafficDirect(handle: TrafficStream, onSample: (TrafficSample) -> Unit) {
        val c = URL("$BASE/traffic").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            handle.attach(c)
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer " + ClashApiSecret.value)
            c.connectTimeout = 2000
            // The endpoint emits every second. Bound a stalled read so a closed
            // screen generation cannot delay the next reader for 15 seconds.
            c.readTimeout = 5000
            c.inputStream.bufferedReader().use { r ->
                while (true) {
                    handle.checkActive()
                    val line = r.readLine() ?: break
                    handle.checkActive()
                    onSample(parseTraffic(line))
                }
            }
        } finally {
            handle.detach(c)
            c.disconnect()
        }
    }
}

class RootTrafficLooper(private val data: BaseService.Data, private val sc: CoroutineScope) {
    private var job: Job? = null
    private val streamGate = Mutex()
    @Volatile private var stream: RootClashApi.TrafficStream? = null
    // Lifecycle and screen callbacks are serialized on Main. Capability is
    // proved by a real sample, not by the core name or a version string.
    private var cycleActive = false
    private var totalsAvailable = false
    @Volatile private var screen = VpnTrafficScreenState(false)

    @Synchronized
    fun start() {
        stop()
        cycleActive = true
        RootClashApi.viaRoot = false
        reconcileScreen()
    }

    @Synchronized
    fun reconcileScreen(interactive: Boolean = com.niefigger.hub.NieFiggerHub.power.isInteractive) {
        screen = screen.changed(interactive)
        val shouldStream = RootTrafficSamplingPolicy.shouldStream(
            cycleActive && data.state == BaseService.State.Connected, interactive, totalsAvailable)
        if (!shouldStream) {
            if (stream != null) {
                closeStream()
                Logs.d("ROOT traffic: sampling paused")
            }
            return
        }
        if (stream != null) return
        if (DataStore.speedInterval <= 0) return
        val handle = RootClashApi.TrafficStream()
        stream = handle
        job = sc.launch(Dispatchers.IO) {
            try {
                // A resumed cycle waits for the previous reader to unwind;
                // repeated pause/resume cannot accumulate streaming readers.
                streamGate.withLock {
                    handle.checkActive()
                    loop(handle)
                }
            } finally { handle.close() }
        }
    }

    @Synchronized
    fun stop() {
        cycleActive = false
        totalsAvailable = false
        closeStream()
    }

    private fun closeStream() {
        job?.cancel()
        job = null
        stream?.close()
        stream = null
    }

    private suspend fun loop(handle: RootClashApi.TrafficStream) {
        val interval = DataStore.speedInterval
        Logs.d("ROOT traffic: interval=${interval}ms")
        if (interval <= 0) return
        var txTotal = 0L
        var rxTotal = 0L
        val context = currentCoroutineContext()
        var retryMs = 1000L
        var nextPost = 0L
        var postedGeneration: Long? = null
        while (context.isActive) {
            try {
                // A new /traffic connection has its own counter baseline and
                // one-second ticker. A retained legacy stream does not.
                val openedScreen = screen
                var previousSampleGeneration: Long? = null
                RootClashApi.streamTraffic(handle) { sample ->
                    context.ensureActive()
                    retryMs = 1000L
                    // A native absolute counter includes traffic while the
                    // screen was off, and avoids double counting reconnects.
                    // Old cores keep the original continuous delta collector.
                    if (sample.hasTotals) {
                        txTotal = requireNotNull(sample.uploadTotal)
                        rxTotal = requireNotNull(sample.downloadTotal)
                    } else {
                        txTotal += sample.up
                        rxTotal += sample.down
                    }
                    val sampledScreen = screen
                    val validRate = RootTrafficSamplingPolicy.canPublishRate(
                        sampledScreen, previousSampleGeneration, openedScreen, sample.hasTotals)
                    previousSampleGeneration = sampledScreen.generation
                    // The legacy collector still accumulates deltas in IO,
                    // but does not schedule Main work for sleeping UI.
                    if (!sampledScreen.interactive && !sample.hasTotals) return@streamTraffic
                    val now = SystemClock.elapsedRealtime()
                    if (postedGeneration != sampledScreen.generation || now >= nextPost) {
                        postedGeneration = sampledScreen.generation
                        // A baseline must not consume a whole user-configured
                        // refresh interval before the first real rate.
                        nextPost = now + if (validRate) interval.toLong() else minOf(interval.toLong(), 1000L)
                        post(handle, SpeedDisplayData(
                            if (validRate) sample.up else 0L, if (validRate) sample.down else 0L,
                            0L, 0L, txTotal, rxTotal, data.selectorSessionId, now,
                            rateValid = validRate), sample.hasTotals, sampledScreen)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // ядро ещё стартует или соединение оборвалось — повторяем
                Logs.d("root traffic: ${e.message}")
            }
            delay(retryMs)
            retryMs = (retryMs * 2).coerceAtMost(15000L)
        }
    }

    private fun post(handle: RootClashApi.TrafficStream, speed: SpeedDisplayData, hasTotals: Boolean,
                     sampledScreen: VpnTrafficScreenState) {
        sc.launch(Dispatchers.Main.immediate) {
            // Samples queued before a policy pause must not overwrite the
            // waiting notification or statistics from a resumed session.
            if (stream !== handle || data.state != BaseService.State.Connected ||
                speed.sessionId == 0L || data.selectorSessionId != speed.sessionId) return@launch
            // If a legacy core lacks absolute counters, never suspend its
            // stream: doing so would silently lose traffic while asleep.
            totalsAvailable = hasTotals
            val interactive = com.niefigger.hub.NieFiggerHub.power.isInteractive
            if (!interactive) {
                reconcileScreen()
                // Legacy cores still collect deltas but do not publish
                // history or UI work while the display is off.
                return@launch
            }
            if (screen != sampledScreen || !sampledScreen.interactive) return@launch
            val frame = speed
            if (frame.rateValid) data.trafficHistory.record(frame.sessionId, frame.sampledAtMs, frame.rxRateProxy, frame.txRateProxy)
            if (data.binder.callbackIdMap.containsValue(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)) {
                data.binder.broadcast { b ->
                    if (stream === handle && data.state == BaseService.State.Connected &&
                        data.selectorSessionId == frame.sessionId && screen == sampledScreen &&
                        data.binder.callbackIdMap[b] == HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND) {
                        b.cbSpeedUpdate(frame)
                    }
                }
            }
            data.notification?.apply {
                if (listenPostSpeed && screen == sampledScreen && stream === handle) postNotificationSpeedUpdate(frame)
            }
        }
    }
}
