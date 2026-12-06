package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.Mode

/** Native read-only queries; the existing RootDaemon owns all lifecycle transitions and locks. */
internal fun readRootHealth(owner: String, control: (String, Long, Boolean) -> JsonObject?): RootHealth = RootHealth.parse(control("status", 5000, true), owner)

internal fun readRootRecoveryCorePid(pid: Int, mode: String, owner: String, control: (String, Long, Boolean) -> JsonObject?): Int? = runCatching {
    if (pid <= 0) return@runCatching null
    val result = control("status", 3000, true) ?: return@runCatching null
    if (RootHealth.parse(result, owner, pid, mode) != RootHealth.RUNNING) return@runCatching null
    RootHealth.snapshot(result)?.get("corePid")?.takeUnless { it.isJsonNull }
        ?.asInt?.takeIf { it > 0 }
}.getOrNull()

internal fun readRootSessionHealth(pid: Int, mode: String, owner: String, control: (String, Long, Boolean) -> JsonObject?): RootHealth =
    RootHealth.parse(control("status", 5000, true), owner,
        expectedPid = pid.takeIf { it > 0 }, expectedMode = mode)

internal fun readRootMemoryCoreProcess(owner: String, control: (String, Long, Boolean) -> JsonObject?): RootMemoryPolicy.Process? =
    RootMemoryPolicy.process(control("status", 3000, true), owner)

internal fun readRootPhase(owner: String, control: (String, Long, Boolean) -> JsonObject?): String? = runCatching {
    val result = control("status", 5000, true) ?: return null
    if (result.get("code")?.asString != "ok") return null
    val snapshot = RootHealth.snapshot(result) ?: return null
    if (snapshot.get("owner")?.asString != owner ||
        (snapshot.get("supervisorPid")?.asInt ?: 0) <= 0) return null
    snapshot.get("phase")?.asString
}.getOrNull()

internal fun readRootCleanupEvidence(file: String, owner: String): RootCleanupEvidence {
    val path = RootShell.q(file)
    val result = RootShell.run(
        "if [ -L $path ]; then exit 1; elif [ -f $path ]; then cat $path; elif [ -e $path ]; then exit 1; else echo NF_STATE_ABSENT; fi",
        timeoutMs = 5000,
    )
    return RootCleanupEvidence.parse(result.ok, result.out, owner)
}

internal fun RootDaemon.readOwnedSupervisorPid(bootOnly: Boolean, owner: String, control: (String, Long, Boolean) -> JsonObject?): Int? = runCatching {
    val status = control("status", 5000, false) ?: return null
    if (status.get("code")?.asString != "ok") return null
    val snapshot = RootHealth.snapshot(status) ?: return null
    val pid = snapshot.get("supervisorPid")?.asInt ?: return null
    if (pid <= 0 || snapshot.get("owner")?.asString != owner ||
        Mode.values().none { it.wire == snapshot.get("mode")?.asString }) return null
    val bootPaths = listOf(RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath)
    val paths = if (bootOnly) bootPaths else listOf(daemonConfigPath) + bootPaths
    val owned = RootShell.read(
        "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fx " +
            paths.joinToString(" ") { "-e " + RootShell.q(it) }, timeoutMs = 3000)
    pid.takeIf { owned.ok && owned.out.trim() in paths }
}.getOrNull()
