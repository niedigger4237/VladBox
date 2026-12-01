package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** asteriskd v2.3.2, control protocol 2. Only observations for the
 * supervisor PID and mode confirmed by our own startup are accepted. */
internal class RootWatchDecoder(private val expectedPid: Int, private val expectedMode: String) {
    private var initial = false
    private var sequence = 0L
    private var ended = false

    fun accept(line: String): RootHealth? = runCatching {
        if (ended || line.length > MAX_LINE) return null
        val root = JsonParser.parseString(line).asJsonObject
        if (number(root, "protocolVersion") != 2L) return null
        val snapshot: JsonObject
        var nextSequence = sequence
        if (!initial) {
            if (root.get("requestId")?.asString != "watch") return null
            val result = root.getAsJsonObject("result") ?: return null
            if (result.get("code")?.asString == "not_running") {
                initial = true
                ended = true
                return RootHealth.ABSENT
            }
            if (result.get("code")?.asString != "ok") return null
            snapshot = result.getAsJsonObject("snapshot") ?: return null
        } else {
            val event = root.getAsJsonObject("event") ?: return null
            val next = number(event, "sequence") ?: return null
            if (next <= sequence) return null
            val type = event.get("type")?.asString ?: return null
            if (type !in setOf("starting", "running", "rules-changed", "stopping",
                    "stopped", "core-exited", "helper-failed", "failed", "paused")) return null
            snapshot = event.getAsJsonObject("snapshot") ?: return null
            if (type in setOf("stopped", "failed") && snapshot.get("phase")?.asString != type) return null
            nextSequence = next
        }
        if (number(snapshot, "supervisorPid") != expectedPid.toLong() ||
            snapshot.get("mode")?.asString != expectedMode ||
            snapshot.get("owner")?.asString != "asteriskbox") return null
        val health = RootHealth.parse(JsonObject().apply {
            addProperty("code", "ok")
            add("snapshot", snapshot)
        }, "asteriskbox")
        if (health == RootHealth.UNKNOWN) return null
        initial = true
        sequence = nextSequence
        health
    }.getOrNull()

    private fun number(obj: JsonObject, key: String): Long? =
        obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toLongOrNull()

    companion object { const val MAX_LINE = 65536 }
}

/** Retry policy: an initial snapshot alone does not prove a healthy stream.
 * Back off on short-lived connections while keeping terminal confirmation fast. */
internal object RootWatchRetryPolicy {
    const val LEASE_SECONDS = 300L
    const val INITIAL_TIMEOUT_MS = 8_000L
    const val QUIET_TIMEOUT_MS = (LEASE_SECONDS + 10L) * 1000L
    const val MIN_RETRY_MS = 2_000L
    const val MAX_RETRY_MS = 60_000L
    private const val STABLE_MS = 30_000L

    fun canWatch(pid: Int): Boolean = pid > 0

    fun retryAfter(previous: Long, received: Boolean, durationMs: Long,
                   serviceControlArmed: Boolean = true): Long =
        if (received && durationMs >= STABLE_MS) MIN_RETRY_MS
        else (previous * 2).coerceIn(
            if (serviceControlArmed) MIN_RETRY_MS else 10_000L, MAX_RETRY_MS)

    // Keep responsive native policy transitions and independent terminal
    // confirmation. Without Service Control, fallback must not increase
    // the old stable ten-second status cadence when watch is unavailable.
    fun statusInterval(state: RootHealth, serviceControlArmed: Boolean = true): Long =
        when (state) {
            RootHealth.ABSENT, RootHealth.FAILED, RootHealth.TRANSITIONING -> 2_000L
            else -> if (serviceControlArmed) 5_000L else 10_000L
        }
}

/** An isolated stream, never queued on the shared read-only shell. One local
 * reader at a time and one root-side flock lease, including across app-process
 * replacement. No control mutation; never kill a supervisor by PID/name. */
internal object RootWatch {
    private val readerGate = Mutex()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun events(binary: File, pid: Int, mode: String): Flow<RootHealth> = callbackFlow {
        val process = AtomicReference<Process?>()
        val closed = AtomicBoolean(false)
        val reader = launch(Dispatchers.IO) {
            if (!readerGate.tryLock()) {
                close()
                return@launch
            }
            var p: Process? = null
            try {
                val dir = RootShell.q(RootDaemon.runDir)
                val lock = RootShell.q("${RootDaemon.runDir}/nf-watch.lock")
                // The lock descriptor is inherited by timeout and the watch
                // client. A detached child cannot overlap another watch.
                val command = "umask 077; test -d $dir && test ! -L $dir && " +
                    "test \"\$(stat -c %u $dir)\" = 0 && test ! -L $lock || exit 1; " +
                    "exec 9>$lock; flock -n -x 9 || exit 75; " +
                    "exec timeout -k 1s ${RootWatchRetryPolicy.LEASE_SECONDS}s ${RootShell.q(binary)} watch"
                val active = ProcessBuilder("su", "-c", command)
                    .redirectError(File("/dev/null")).start()
                p = active
                process.set(active)
                if (closed.get()) return@launch
                active.outputStream.close()
                val decoder = RootWatchDecoder(pid, mode)
                active.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                    while (!closed.get()) {
                        val line = StringBuilder()
                        while (true) {
                            val c = input.read()
                            if (c < 0) return@launch
                            if (c == 10) break
                            if (line.length >= RootWatchDecoder.MAX_LINE) return@launch
                            line.append(c.toChar())
                        }
                        val health = decoder.accept(line.toString()) ?: break
                        // Bounded channel backpressure, not an unbounded queue
                        // or a new task/thread per event.
                        send(health)
                        if (health == RootHealth.ABSENT || health == RootHealth.FAILED) break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The caller falls back to an independent status check.
            } catch (_: OutOfMemoryError) {
                // Telemetry resource exhaustion must not restart the app.
            } finally {
                process.compareAndSet(p, null)
                p?.let { child ->
                    runCatching { if (child.isAlive) child.destroyForcibly() }
                    runCatching { child.outputStream.close() }
                    runCatching { child.inputStream.close() }
                    runCatching { child.errorStream.close() }
                    runCatching { child.waitFor(1L, TimeUnit.SECONDS) }
                }
                readerGate.unlock()
                close()
            }
        }
        awaitClose {
            closed.set(true)
            // Unblock a blocking reader before cancelling. The reader owns
            // final stream closure and bounded wait for the local su process.
            runCatching { process.get()?.destroyForcibly() }
            reader.cancel()
        }
    }
}
