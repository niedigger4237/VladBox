package io.nekohasekai.sagernet.bg.root

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Keep private ROOT logs private. Use one optional directory inotify stream,
 * not an app-UID FileObserver on a 0700 directory. The stream carries only
 * change notifications, never log content. Existing bounded reads own offsets,
 * rotation, redaction and delivery. */
internal class RootLogWakeup(
    private val directory: String,
    private val names: Set<String>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val process = AtomicReference<Process?>()
    private val signal = Semaphore(0)
    @Volatile var hasEvents = false
        private set

    fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        scope.launch {
            // An older cancelled reader must finish before another one starts.
            if (!observerSlot.compareAndSet(false, true)) return@launch
            try {
                var failures = 0
                while (isActive && !closed.get() && failures < 3) {
                    val at = SystemClock.elapsedRealtime()
                    var p: Process? = null
                    try {
                        val command = "command -v inotifyd >/dev/null 2>&1 || exit 127; " +
                            "exec timeout -k 1s 120s inotifyd - " +
                            RootShell.q("$directory:cewmyndDM")
                        val child = ProcessBuilder("su", "-c", command)
                            .redirectErrorStream(true).start()
                        p = child
                        process.set(child)
                        if (closed.get()) break
                        child.outputStream.close()
                        child.inputStream.bufferedReader().use { input ->
                            while (isActive && !closed.get()) {
                                val line = input.readLine() ?: break
                                if (RootLogWakeupPolicy.matches(line, directory, names)) {
                                    hasEvents = true
                                    // Only one outstanding wakeup; no unbounded queue.
                                    if (signal.availablePermits() == 0) signal.release()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Unsupported tool, denied root, or lost stream: polling remains available.
                    } catch (_: OutOfMemoryError) {
                        break
                    } finally {
                        process.compareAndSet(p, null)
                        runCatching { p?.destroyForcibly() }
                        hasEvents = false
                    }
                    if (!isActive || closed.get()) break
                    // A normal lease expiry can renew. Repeated early failures
                    // permanently fall back to the existing poller for this session.
                    failures = if (SystemClock.elapsedRealtime() - at >= 110_000L) 0 else failures + 1
                    if (failures < 3) delay(if (failures == 0) 250L else 5_000L * failures)
                }
            } finally {
                hasEvents = false
                observerSlot.set(false)
            }
        }
    }

    /** Coalesce bursts and preserve the minimum interval between log batches. */
    fun awaitChange(timeoutMs: Long) {
        val at = SystemClock.elapsedRealtime()
        if (signal.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) {
            val remaining = 1500L - (SystemClock.elapsedRealtime() - at)
            if (remaining > 0) Thread.sleep(remaining)
            signal.drainPermits()
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        hasEvents = false
        scope.cancel()
        // The root-side timeout also bounds a descendant if su does not
        // propagate termination. Never kill an unverified PID by name.
        runCatching { process.getAndSet(null)?.destroyForcibly() }
    }

    companion object {
        private val observerSlot = AtomicBoolean(false)
    }
}

/** Pure policy for tests. Directory events are hints, not file contents. */
internal object RootLogWakeupPolicy {
    fun matches(line: String, directory: String, names: Set<String>): Boolean {
        if (line.length > 8192) return false
        val fields = line.split('\t', limit = 3)
        if (fields.size !in 2..3 || fields[1] != directory) return false
        val flags = fields[0]
        if (flags.isEmpty() || flags.any { it !in "cewmyndDMuox" }) return false
        return if (fields.size == 3) fields[2] in names
        else flags.any { it in "DMuox" }
    }

    fun delayMs(failedPolls: Int, received: Boolean, idlePolls: Int, observing: Boolean): Long =
        when {
            failedPolls > 0 -> (1500L shl failedPolls.coerceAtMost(5)).coerceAtMost(30_000L)
            received -> 1500L
            observing -> 30_000L // periodic reconciliation also catches missed events
            else -> RootIdlePolling.logDelayMs(idlePolls)
        }
}
