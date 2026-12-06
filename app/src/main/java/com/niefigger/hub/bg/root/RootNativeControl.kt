package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import java.io.File

/** Native command transport; lifecycle ordering and synchronization remain in RootDaemon. */
internal fun rootNativeStatus(controlBinary: File): String = RootShell.run("${RootShell.q(controlBinary)} status 2>&1", timeoutMs = 5_000).out.trim()

internal fun rootNativeControl(controlBinary: File, command: String, timeout: Long, telemetry: Boolean): JsonObject? {
    // Startup, teardown, and tether transaction verification must not
    // queue behind diagnostic telemetry or a busy reusable shell.
    val response = if (telemetry && command == "status")
        RootShell.read("${RootShell.q(controlBinary)} status", timeoutMs = timeout)
    else RootShell.run("${RootShell.q(controlBinary)} $command", timeoutMs = timeout)
    return runCatching {
        if (response.code !in listOf(0, 3)) return null
        parseRootControlResult(response.out, command)
    }.getOrNull()
}
