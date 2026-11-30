package io.nekohasekai.sagernet.bg.root

import com.topjohnwu.superuser.Shell
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Reuse one libsu shell per app process for bounded read-only telemetry.
 * Critical mutations retain RootShell.run's isolated command semantics.
 * Never replay a request automatically on another transport.
 */
internal object RootReadShell {
    private val gate = Semaphore(1, true)
    private var shell: Shell? = null
    private const val MAX_CHARS = 8 * 1024 * 1024

    fun run(command: String, timeoutMs: Long): RootShell.Result {
        val started = System.nanoTime()
        fun remaining(): Long = (timeoutMs -
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).coerceAtLeast(0)
        var acquired = false
        return try {
            acquired = gate.tryAcquire(timeoutMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            if (!acquired || remaining() < 1000L)
                return RootShell.Result(-1, "", "root telemetry queue timeout")
            // Keep the app's existing mount namespace; do not set MOUNT_MASTER.
            val active = shell?.takeIf { it.isAlive && it.isRoot } ?: run {
                invalidate()
                Shell.Builder.create().setTimeout(3).build().also { shell = it }
            }
            if (!active.isRoot) {
                invalidate()
                return RootShell.Result(-1, "", "root telemetry access unavailable")
            }
            val left = remaining()
            if (left < 1000L) return RootShell.Result(-1, "", "root telemetry timeout")
            val out = BoundedLines()
            val err = BoundedLines()
            // An independent child shell preserves cwd, env and shell flags.
            // Bound the command inside the persistent shell as well as the
            // caller's wait. These read-only commands never daemonize.
            val seconds = (left / 1000L).coerceAtLeast(1L)
            val job = active.newJob().add(
                "timeout -k 1s ${seconds}s sh -c ${RootShell.q(command)}"
            ).to(out, err).enqueue()
            val result = try {
                job.get(remaining().coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                job.cancel(true)
                throw e
            }
            if (out.overflow || err.overflow)
                RootShell.Result(-1, "", "root telemetry output exceeds limit")
            else RootShell.Result(result.code, out.joinToString("\n").trim(), err.joinToString("\n").trim())
        } catch (_: InterruptedException) {
            if (acquired) invalidate()
            Thread.currentThread().interrupt()
            RootShell.Result(-1, "", "interrupted")
        } catch (_: java.util.concurrent.TimeoutException) {
            if (acquired) invalidate()
            RootShell.Result(-1, "", "root telemetry timeout")
        } catch (_: OutOfMemoryError) {
            if (acquired) invalidate()
            RootShell.Result(-1, "", "root telemetry resource exhausted")
        } catch (e: Exception) {
            if (acquired) invalidate()
            RootShell.Result(-1, "", e.message ?: e.javaClass.simpleName)
        } finally {
            if (acquired) gate.release()
        }
    }

    private fun invalidate() {
        val old = shell
        shell = null
        runCatching { old?.close() }
    }

    // Drop excess lines but continue draining the command to avoid a pipe stall.
    private class BoundedLines : ArrayList<String>() {
        private var chars = 0
        var overflow = false
            private set
        override fun add(element: String): Boolean {
            if (overflow || element.length >= MAX_CHARS - chars) {
                overflow = true
                return false
            }
            chars += element.length + 1
            return super.add(element)
        }
    }
}
