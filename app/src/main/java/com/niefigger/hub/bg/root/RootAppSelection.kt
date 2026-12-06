package com.niefigger.hub.bg.root

import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.DataStore

/** Resolve configured application UIDs using the existing Android and ROOT lookup paths. */
internal fun resolveRootAppUids(): List<Int> {
    val pm = NieFiggerHub.application.packageManager
    val keys = DataStore.individual.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    val priv = Regex("u(\\d+):(.+)")
    val uids = HashSet<Int>()
    // apps of the main space
    keys.filter { !priv.matches(it) }.forEach { k -> runCatching { pm.getApplicationInfo(k, 0).uid }.getOrNull()?.let(uids::add) }
    // apps of the private space / other users: "u<user>:<package>", the uid is looked up as root
    val byUser = keys.mapNotNull { priv.matchEntire(it) }.groupBy({ it.groupValues[1] }, { it.groupValues[2] })
    for ((user, pkgs) in byUser) {
        val out = RootShell.run("pm list packages -U --user $user", timeoutMs = 15_000).out
        val map = out.lineSequence().mapNotNull { Regex("package:(\\S+)\\s+uid:(\\d+)").find(it) }
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        pkgs.forEach { p -> map[p]?.let(uids::add) }
    }
    return uids.sorted()
}
