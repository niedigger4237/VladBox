package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.Mode

internal data class PendingRootBootOwner(val pid: Int, val mode: String, val policy: Boolean?)

/** Read-only cancellation preparation, independent of selected profile and boot revision. */
internal fun readPendingRootBootOwner(before: JsonObject, owner: String): PendingRootBootOwner? {
    if (before.get("code")?.asString != "ok") return null
    val snapshot = RootHealth.snapshot(before) ?: return null
    val pid = snapshot.get("supervisorPid")?.asInt ?: return null
    val mode = snapshot.get("mode")?.asString ?: return null
    if (pid <= 0 || snapshot.get("owner")?.asString != owner ||
        Mode.values().none { it.wire == mode }) return null
    val paths = listOf(RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath)
    val owned = RootShell.read(
        "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fx " +
            paths.joinToString(" ") { "-e " + RootShell.q(it) }, timeoutMs = 3000)
    val path = owned.out.trim()
    if (!owned.ok || path !in paths) return null

    // Even if policy cannot be read, explicit Stop still shuts down the
    // proven boot owner. Restart requires a separately verified state.
    val policy = runCatching {
        val config = RootShell.read("cat ${RootShell.q(path)}", timeoutMs = 3000)
        if (!config.ok) return@runCatching null
        val doc = com.google.gson.JsonParser.parseString(config.out).asJsonObject
        if (doc.get("owner").asString != owner || doc.get("mode").asString != mode) null
        else doc.getAsJsonObject("serviceControl").get("enabled").asBoolean
    }.getOrNull()
    return PendingRootBootOwner(pid, mode, policy)
}
