package io.nekohasekai.sagernet.bg.root

import io.nekohasekai.sagernet.ktx.Logs
import java.io.File

/** Minimal `su` helper. Every call is a separate `su -c` so no state is shared. */
object RootShell {

    data class Result(val code: Int, val out: String, val err: String) {
        val ok get() = code == 0
    }

    // Bounded across all callers in this process. Do not create reader threads
    // for each short-lived su command; inherited pipes can keep them alive.
    private val slots = java.util.concurrent.Semaphore(4, true)
    private const val MAX_OUTPUT_BYTES = 8L * 1024 * 1024

    fun run(vararg script: String, timeoutMs: Long = 20_000): Result {
        var process: Process? = null
        var stdout: File? = null
        var stderr: File? = null
        var acquired = false
        val started = System.nanoTime()
        fun remainingMs(): Long = (timeoutMs -
            java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).coerceAtLeast(0)
        return try {
            acquired = slots.tryAcquire(timeoutMs.coerceAtLeast(0), java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!acquired || remainingMs() == 0L) return Result(-1, "", "root command queue timeout")
            // ProcessBuilder opens private app files before exec. Separate stdout
            // and stderr preserve JSON/control protocols and avoid pipe deadlocks.
            val dir = io.nekohasekai.sagernet.SagerNet.application.cacheDir
            val outFile = File.createTempFile("root-command-", ".out", dir).also { stdout = it }
            val errFile = File.createTempFile("root-command-", ".err", dir).also { stderr = it }
            val p = ProcessBuilder("su", "-c", script.joinToString("\n"))
                .redirectOutput(outFile)
                .redirectError(errFile)
                .start()
            process = p
            p.outputStream.close()
            if (!p.waitFor(remainingMs(), java.util.concurrent.TimeUnit.MILLISECONDS))
                return Result(-1, "", "timeout")
            fun read(file: File): String? {
                if (file.length() > MAX_OUTPUT_BYTES) return null
                // Also bound the actual read in case a descendant still writes.
                return file.inputStream().use { input ->
                    val buffer = ByteArray(8192)
                    val data = java.io.ByteArrayOutputStream()
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (data.size().toLong() + n > MAX_OUTPUT_BYTES) return null
                        data.write(buffer, 0, n)
                    }
                    data.toString(Charsets.UTF_8.name()).trim()
                }
            }
            val out = read(outFile) ?: return Result(-1, "", "root stdout exceeds limit")
            val err = read(errFile) ?: return Result(-1, "", "root stderr exceeds limit")
            Result(p.exitValue(), out, err)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Result(-1, "", "interrupted")
        } catch (_: OutOfMemoryError) {
            // A failed pthread_create is resource exhaustion, not a reason
            // to crash the service or launch another automatic process.
            Result(-1, "", "root command resource exhausted")
        } catch (e: Exception) {
            Logs.w(e)
            Result(-1, "", e.message ?: e.javaClass.simpleName)
        } finally {
            process?.let { p ->
                runCatching { if (p.isAlive) p.destroyForcibly() }
                runCatching { p.outputStream.close() }
                runCatching { p.inputStream.close() }
                runCatching { p.errorStream.close() }
            }
            stdout?.delete()
            stderr?.delete()
            if (acquired) slots.release()
        }
    }

    /** Read-only telemetry via the reusable shell. Never use for mutations
     * or commands that intentionally leave descendants running. */
    fun read(vararg script: String, timeoutMs: Long = 5_000): Result =
        RootReadShell.run(script.joinToString("\n"), timeoutMs)

    enum class Access { GRANTED, UNAVAILABLE, UNKNOWN }

    /** Distinguish confirmed lack of usable su from a delayed root-manager prompt or transient I/O error. */
    fun probeAccess(): Access {
        val result = run("id -u", timeoutMs = 30000)
        if (result.ok && result.out.trim() == "0") return Access.GRANTED
        if (result.ok && result.out.trim().toIntOrNull() != null) return Access.UNAVAILABLE
        val diagnostic = (result.err + "\n" + result.out).lowercase(java.util.Locale.ROOT)
        if (result.code == -1) {
            // ProcessBuilder reports ENOENT when su is not accessible in this app's namespace.
            if ("error=2," in diagnostic || "enoent" in diagnostic || "error=13," in diagnostic)
                return Access.UNAVAILABLE
            return Access.UNKNOWN
        }
        if (result.code == 126 || result.code == 127 ||
            listOf("permission denied", "access denied", "root access denied", "not allowed",
                "not authorized", "su: denied", "request rejected").any { it in diagnostic })
            return Access.UNAVAILABLE
        // A silent nonzero exit may be an authorization rejection, but not proof.
        return Access.UNKNOWN
    }

    fun isAvailable(): Boolean = run("id -u").let { it.ok && it.out.trim() == "0" }

    /** Single-quote a value for a shell command. */
    fun q(v: String) = "'" + v.replace("'", "'\\''") + "'"

    fun q(f: File) = q(f.absolutePath)
}
