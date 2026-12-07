package com.niefigger.hub.bg.root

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
