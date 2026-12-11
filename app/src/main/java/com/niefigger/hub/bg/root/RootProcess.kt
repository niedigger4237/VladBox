package com.niefigger.hub.bg.root

import android.os.Build
import java.io.File
import java.util.concurrent.TimeUnit

internal object RootProcess {
    fun start(script: String, stdout: File? = null, stderr: File): Process {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return ProcessBuilder("su", "-c", script).apply {
                if (stdout != null) redirectOutput(stdout)
                redirectError(stderr)
            }.start()
        }
        // Open files in the app's context, as ProcessBuilder does on newer Android.
        // exec keeps the local process handle attached to su for cancellation.
        val command = buildString {
            append("exec su -c ")
            append(RootShell.q(script))
            if (stdout != null) {
                append(" >")
                append(RootShell.q(stdout))
            }
            append(" 2>")
            append(RootShell.q(stderr))
        }
        return ProcessBuilder("/system/bin/sh", "-c", command).start()
    }

    fun awaitExit(process: Process, timeoutMs: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }
        val started = System.nanoTime()
        val timeout = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                val remaining = timeout - (System.nanoTime() - started)
                if (remaining <= 0L) return false
                TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(20)))
            }
        }
    }

    fun destroy(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) process.destroyForcibly()
        else process.destroy()
    }
}
