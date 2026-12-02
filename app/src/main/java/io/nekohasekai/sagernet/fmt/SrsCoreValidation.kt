package io.nekohasekai.sagernet.fmt

import android.os.Build
import android.os.SystemClock
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.root.RootCore
import java.io.File

/** Validate using the exact bundled executable, without root, starting a
 * tunnel, reading the live profile or loading untrusted rules in the app VM. */
internal object SrsCoreValidation {
    @Synchronized
    fun requireValid(file: File) {
        require(file.isFile && file.length() in 1L..SrsIntegrity.MAX_FILE_BYTES &&
            file.inputStream().buffered().use { SrsIntegrity.valid(it) }) { "Invalid or unsupported SRS file" }
        val executable = RootCore.bundled
        check(executable.isFile && executable.canExecute()) { "Bundled SRS validator unavailable" }
        val cache = SagerNet.application.cacheDir
        val config = File.createTempFile("srs-check-", ".json", cache)
        try {
            config.writeText(JsonObject().apply {
                add("outbounds", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("type", "direct")
                        addProperty("tag", "direct")
                    })
                })
                add("route", JsonObject().apply {
                    addProperty("final", "direct")
                    add("rule_set", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("type", "local")
                            addProperty("tag", "validation")
                            addProperty("format", "binary")
                            addProperty("path", file.absolutePath)
                        })
                    })
                })
            }.toString())
            val process = ProcessBuilder(executable.absolutePath, "check", "-c", config.absolutePath)
                .directory(cache).redirectErrorStream(true).start()
            // Drain output without retaining untrusted rule strings or logs.
            val drain = Thread {
                runCatching {
                    process.inputStream.use { stream ->
                        val buffer = ByteArray(4096)
                        while (stream.read(buffer) != -1) { /* discard */ }
                    }
                }
            }.apply { isDaemon = true; start() }
            try {
                process.outputStream.close()
                val deadline = SystemClock.elapsedRealtime() + 20000L
                while (true) {
                    val code = try { process.exitValue() } catch (_: IllegalThreadStateException) { null }
                    if (code != null) {
                        require(code == 0) { "SRS rejected by bundled sing-box" }
                        break
                    }
                    check(SystemClock.elapsedRealtime() < deadline) { "SRS validation timed out" }
                    Thread.sleep(50)
                }
            } finally {
                if (Build.VERSION.SDK_INT >= 26) process.destroyForcibly() else process.destroy()
                drain.join(500)
            }
        } finally {
            config.delete()
        }
    }
}
