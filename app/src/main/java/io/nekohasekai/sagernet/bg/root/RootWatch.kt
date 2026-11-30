package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.io.File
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
            sequence = next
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
        health
    }.getOrNull()

    private fun number(obj: JsonObject, key: String): Long? =
        obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toLongOrNull()

    companion object { const val MAX_LINE = 65536 }
}

/** One isolated streaming command per owner, not the shared telemetry shell.
 * Closing the collector destroys its local process. The root-side timeout
 * also bounds the lifetime if su fails to propagate termination to its child.
 * No root mutation, automatic core restart, or new per-event reader thread. */
internal object RootWatch {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun events(binary: File, pid: Int, mode: String): Flow<RootHealth> = callbackFlow {
        val process = AtomicReference<Process?>()
        val closed = AtomicBoolean(false)
        val reader = launch(Dispatchers.IO) {
            var p: Process? = null
            try {
                val active = ProcessBuilder("su", "-c",
                    "exec timeout -k 1s 120s ${RootShell.q(binary)} watch")
                    .redirectErrorStream(true).start()
                p = active
                process.set(active)
                if (closed.get()) return@launch
                active.outputStream.close()
                val decoder = RootWatchDecoder(pid, mode)
                active.inputStream.bufferedReader().use { input ->
                    while (!closed.get()) {
                        // Bound each line before allocating a full JSON response.
                        val line = StringBuilder()
                        while (true) {
                            val c = input.read()
                            if (c < 0) return@launch
                            if (c == 10) break
                            if (line.length >= RootWatchDecoder.MAX_LINE) return@launch
                            line.append(c.toChar())
                        }
                        val health = decoder.accept(line.toString()) ?: break
                        if (!trySend(health).isSuccess) break
                        if (health == RootHealth.ABSENT || health == RootHealth.FAILED) break
                    }
                }
            } catch (_: Exception) {
                // The caller falls back to an independent status check.
            } catch (_: OutOfMemoryError) {
                // Do not restart the app merely because telemetry cannot start.
            } finally {
                process.compareAndSet(p, null)
                runCatching { p?.destroyForcibly() }
                close()
            }
        }
        awaitClose {
            closed.set(true)
            runCatching { process.getAndSet(null)?.destroyForcibly() }
            reader.cancel()
        }
    }
}
