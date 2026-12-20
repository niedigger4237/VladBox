package com.niefigger.hub.bg.root

import java.io.File
import java.util.concurrent.TimeUnit

internal object RootProcess {
    fun start(script: String, stdout: File? = null, stderr: File): Process =
        ProcessBuilder("su", "-c", script).apply {
            if (stdout != null) redirectOutput(stdout)
            redirectError(stderr)
        }.start()

    fun awaitExit(process: Process, timeoutMs: Long): Boolean =
        process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)

    fun destroy(process: Process) {
        process.destroyForcibly()
    }
}
