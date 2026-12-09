package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.util.logging.Logs

/** Called synchronously under RootDaemon's shutdown monitor, after boot fencing and worker teardown. */
internal fun RootDaemon.verifyRootSupervisorShutdown(
    forStartup: Boolean, bootOnly: Boolean, expectedSupervisorPid: Int?,
    expectedMode: String?, handoff: ((JsonObject) -> Unit)?, owner: String,
    control: (String, Long) -> JsonObject?, clearAppTetherRules: () -> Boolean,
): Boolean {
    val evidencePath = statePath
    val bootPaths = listOf(RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath)
    val configPaths = if (bootOnly) bootPaths else listOf(daemonConfigPath) + bootPaths
    val before = control("status", 5000) ?: return false
    if (before.get("code")?.asString == "not_running") {
        val evidence = cleanupEvidence(evidencePath)
        val appClean = clearAppTetherRules()
        if (!appClean) return false
        if (evidence == RootCleanupEvidence.STOPPED || evidence == RootCleanupEvidence.NO_STATE) return true
        // A vanished socket is not a cleanup ACK. Preserve the existing
        // startup recovery path only: native startup reconciles its owned
        // catalog before applying new rules. Do not call an explicit stop
        // successful when prior native state is incomplete or unreadable.
        Logs.w("ROOT supervisor absent: persisted cleanup evidence=$evidence; " +
            if (forStartup) "native startup reconciliation required" else "cleanup not confirmed")
        return forStartup
    }
    val snapshot = before.get("snapshot")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
    val pid = snapshot.get("supervisorPid")
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.toIntOrNull() ?: return false
    if (snapshot.get("owner")?.asString != owner || pid <= 0 ||
        (expectedSupervisorPid != null && expectedSupervisorPid != pid) ||
        (expectedMode != null && snapshot.get("mode")?.asString != expectedMode)) {
        Logs.w("ROOT supervisor: refusing to stop a foreign owner")
        return false
    }
    val owned = RootShell.run(
        "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fx ${configPaths.joinToString(" ") { "-e " + RootShell.q(it) }} >/dev/null",
        timeoutMs = 3000
    )
    if (!owned.ok) {
        Logs.w("ROOT supervisor: cannot verify previous process ownership")
        return false
    }
    // Remove only our tagged exceptions before the native TUN is torn down.
    RootTunForwarding.clear()
    val result = control(if (handoff == null) "shutdown" else "shutdown-handoff", 30000) ?: return false
    val code = result.get("code")?.asString
    if (code != "ok" && code != "not_running") return false
    if (code == "ok") {
        val ack = result.get("snapshot")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        val ackPid = ack.get("supervisorPid")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toIntOrNull()
        if (ackPid != pid || ack.get("owner")?.asString != owner ||
            ack.get("mode")?.asString != snapshot.get("mode")?.asString ||
            ack.get("phase")?.asString != "stopped") return false
    }
    // An ACK is not sufficient: the existing cleanup proof is mandatory.
    if (code == "ok") handoff?.invoke(result)
    repeat(6) {
        if (control("status", 5000)?.get("code")?.asString == "not_running") {
            // Do not trust the pre-shutdown forwarding check: netd may
            // rebuild chains while the native supervisor stops.
            val appClean = clearAppTetherRules()
            val evidence = cleanupEvidence(evidencePath)
            val confirmed = appClean && evidence == RootCleanupEvidence.STOPPED
            if (confirmed) Logs.i("ROOT supervisor: previous session cleaned and stopped")
            else Logs.w("ROOT supervisor: post-stop verification failed: appClean=$appClean state=$evidence")
            return confirmed
        }
        Thread.sleep(250)
    }
    return false
}
