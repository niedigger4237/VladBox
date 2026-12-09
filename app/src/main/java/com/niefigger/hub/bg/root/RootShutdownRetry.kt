package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.util.logging.Logs

/** Bounded retry under the caller's existing shutdown monitor, after boot fencing. */
internal fun RootDaemon.retryRootSupervisorShutdown(
    bootOnly: Boolean, expectedPid: Int?, control: (String, Long) -> JsonObject?,
    shutdown: (Int?) -> Boolean,
): Boolean {
    val pid = expectedPid ?: ownedSupervisorPid(bootOnly)
    fun attempt(): Boolean = runCatching {
        shutdown(pid)
    }.getOrElse { Logs.w(it); false }
    if (attempt()) return true
    if (pid == null) return false
    Thread.sleep(300)
    val status = control("status", 5000) ?: return false
    val absent = status.get("code")?.asString == "not_running"
    if (!RootShutdownPolicy.mayRetry(pid, if (absent) null else ownedSupervisorPid(bootOnly), absent))
        return false
    Logs.w("ROOT shutdown: retrying cleanup once for verified supervisor pid=$pid")
    return attempt()
}
