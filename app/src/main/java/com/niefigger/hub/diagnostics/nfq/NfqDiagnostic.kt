package com.niefigger.hub.diagnostics.nfq

import android.content.Context
import android.os.Process as AndroidProcess
import com.niefigger.hub.bg.root.RootProcess
import com.niefigger.hub.bg.root.RootShell
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** One foreground session per app process. No transport or service hooks. */
internal object NfqDiagnostic {
    private val busy = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    @Volatile private var child: Process? = null
    private val gate = Any()

    private fun script(context: Context, mode: String, hash: String = ""): String {
        require(mode in listOf("probe", "start", "local"))
        require(mode == "probe" || hash.matches(Regex("[0-9a-f]{64}")))
        val source = context.assets.open("nfq-diagnostics/session.sh").bufferedReader().use { it.readText() }
        return "sh -c ${RootShell.q(source)} s15e ${RootShell.q(mode)} ${RootShell.q(hash)} ${AndroidProcess.myUid()}"
    }

    fun probe(context: Context): RootShell.Result = RootShell.run(script(context, "probe"), timeoutMs = 25_000)

    fun stop() {
        synchronized(gate) {
            stopped.set(true)
            runCatching { child?.outputStream?.close() }
        }
    }

    private fun read(file: File): String = file.inputStream().use {
        val bytes = ByteArray(32_768)
        var pos = 0
        while (pos < bytes.size) {
            val n = it.read(bytes, pos, bytes.size - pos)
            if (n < 0) break
            pos += n
        }
        String(bytes, 0, pos, Charsets.UTF_8)
    }

    fun run(context: Context, hash: String, local: Boolean, allowed: () -> Boolean, log: (String) -> Unit): Boolean {
        synchronized(gate) {
            if (!allowed() || !busy.compareAndSet(false, true)) { log("ERROR: session busy"); return false }
            stopped.set(false)
        }
        var out: File? = null
        var err: File? = null
        var proc: Process? = null
        var server: java.net.ServerSocket? = null
        try {
            if (local) server = LoopbackIntegrity.reserve()
            val stdout = File.createTempFile("nfq-s15e-", ".out", context.cacheDir).also { out = it }
            val stderr = File.createTempFile("nfq-s15e-", ".err", context.cacheDir).also { err = it }
            val p = RootProcess.start(script(context, if (local) "local" else "start", hash), stdout, stderr)
            proc = p
            synchronized(gate) {
                child = p
                if (stopped.get() || !allowed()) { stopped.set(true); p.outputStream.close() }
            }
            val start = System.nanoTime()
            var ready = false
            while (!stopped.get() && !RootProcess.awaitExit(p, 150)) {
                val report = read(stdout)
                if (report.lineSequence().any { it.trim() == "READY" }) { log(report); ready = true; break }
                if (System.nanoTime() - start > 25_000_000_000L) break
            }
            var integrity = ready && !stopped.get()
            if (integrity && local) integrity = LoopbackIntegrity.run(requireNotNull(server), stopped::get, log)
            if (integrity && !local) {
                // Bounded observation: user can stop sooner. No rules exist in this mode.
                val deadline = System.nanoTime() + 15_000_000_000L
                while (!stopped.get() && System.nanoTime() < deadline && !RootProcess.awaitExit(p, 150)) Unit
                integrity = !stopped.get()
            }
            synchronized(gate) {
                if (integrity && !stopped.get()) { p.outputStream.write("DONE\n".toByteArray()); p.outputStream.flush() }
                p.outputStream.close()
            }
            val exited = RootProcess.awaitExit(p, 40_000)
            val report = read(stdout)
            log(report)
            val errors = read(stderr)
            if (errors.isNotBlank()) log(errors)
            return integrity && exited && p.exitValue() == 0 &&
                report.lineSequence().any { it == "SESSION PASS" } &&
                report.lineSequence().any { it == "CLEANUP PASS" }
        } catch (e: Exception) {
            log("ERROR: ${e.javaClass.simpleName}: ${e.message.orEmpty()}")
            return false
        } finally {
            runCatching { server?.close() }
            proc?.let { p ->
                runCatching { p.outputStream.close() }
                val exited = runCatching { RootProcess.awaitExit(p, 40_000) }.getOrDefault(false)
                if (!exited) log("ERROR: supervisor timeout; cleanup not confirmed")
                // Do not force-kill root supervisor; its bounded script owns cleanup.
                out?.let { runCatching { log(read(it)) } }
                err?.let { runCatching { val e = read(it); if (e.isNotBlank()) log(e) } }
            }
            out?.delete()
            err?.delete()
            synchronized(gate) { child = null; busy.set(false) }
        }
    }
}
