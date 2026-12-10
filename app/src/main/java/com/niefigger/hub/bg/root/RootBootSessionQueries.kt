package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.BootSession
import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.database.DataStore
import java.io.File

/** Read-only autonomous boot verification; adoption and state publication remain in RootDaemon. */
internal fun readRootBootSnapshotRevision(profileId: Long): String? = runCatching {
    if (!RootBoot.adoptionEnabled() || profileId <= 0 ||
        DataStore.selectedProxy != profileId || DataStore.currentProfile != profileId) return null
    val bootDir = File(RootBoot.bootConfigPath).parentFile ?: return null
    val marker = File(bootDir, "ready")
    val revisionFile = File(bootDir, "input-revision")
    val result = RootShell.read(
        "test -s ${RootShell.q(marker)} && cat ${RootShell.q(revisionFile)}", timeoutMs = 3000)
    result.out.trim().takeIf { result.ok && RootBootInputs.matches(it) }
}.getOrNull()

internal fun RootDaemon.readRootBootSession(profileId: Long, owner: String, control: (String, Long, Boolean) -> JsonObject?): BootSession? = runCatching {
    if (!DataStore.configurationStore.getBoolean("startOnBoot", false) ||
        profileId <= 0 || DataStore.selectedProxy != profileId ||
        DataStore.currentProfile != profileId) return null
    val mode = when (DataStore.serviceMode) {
        com.niefigger.hub.Key.MODE_ROOT_TUN -> Mode.TUN
        com.niefigger.hub.Key.MODE_ROOT_TPROXY -> Mode.TPROXY
        com.niefigger.hub.Key.MODE_ROOT_TUN2SOCKS -> Mode.TUN2SOCKS
        com.niefigger.hub.Key.MODE_ROOT_BPF2SOCKS -> Mode.BPF2SOCKS
        else -> return null
    }
    val result = control("status", 5000, true) ?: return null
    val health = RootHealth.parse(result, owner, expectedMode = mode.wire)
    if (health != RootHealth.RUNNING && health != RootHealth.INACTIVE &&
        health != RootHealth.CYCLE_FAILED) return null
    val snapshot = RootHealth.snapshot(result) ?: return null
    val pid = snapshot.get("supervisorPid").asInt
    val paths = listOf(RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath)
    val owned = RootShell.read(
        "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fx " +
            paths.joinToString(" ") { "-e " + RootShell.q(it) }, timeoutMs = 3000)
    val path = owned.out.trim()
    if (!owned.ok || path !in paths) return null
    val revision = bootSnapshotRevision(profileId) ?: return null
    val config = RootShell.read("cat ${RootShell.q(path)}", timeoutMs = 3000)
    if (!config.ok) return null
    val document = com.google.gson.JsonParser.parseString(config.out).asJsonObject
    if (document.get("owner").asString != owner ||
        document.get("mode").asString != mode.wire) return null
    val armed = document.getAsJsonObject("serviceControl").get("enabled").asBoolean
    val waiting = RootBootAdoptionPolicy.waiting(sessionHealth(pid, mode.wire), armed) ?: return null
    // Bundled-only migration: refuse an autonomous session from a previously
    // selected external core or an older APK's staged executable.
    val stagedCore = "${RootCore.BASE}/bin/libsingbox.so"
    if (document.get("coreExecutablePath")?.asString != stagedCore ||
        !RootShell.read("cmp -s ${RootShell.q(RootCore.bundled)} ${RootShell.q(stagedCore)}", timeoutMs = 5000).ok) return null
    if (!waiting) {
        val corePid = recoveryCorePid(pid, mode.wire) ?: return null
        if (!RootShell.read("cmp -s ${RootShell.q(RootCore.bundled)} /proc/$corePid/exe", timeoutMs = 5000).ok ||
            recoveryCorePid(pid, mode.wire) != corePid) return null
    }
    if (!RootBootInputs.matches(revision)) return null
    BootSession(pid, mode, waiting, armed, path, revision)
}.getOrNull()

internal fun RootDaemon.readAdoptedGeneralUnderlay(live: BootSession, daemon: com.google.gson.JsonObject): Boolean = runCatching {
    val bundled = RootCore.bundled
    val staged = "${RootCore.BASE}/bin/libsingbox.so"
    val expectedConfig = RootUnderlayAdmission.bootCorePath(
        live.configPath, RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath,
        RootBoot.bootCoreConfigPath, RootBoot.runtimeBootCorePath
    ) ?: return false
    if (daemon.get("coreExecutablePath")?.asString != staged ||
        daemon.get("coreConfigPath")?.asString != expectedConfig) return false
    val pid = recoveryCorePid(live.pid, live.mode.wire) ?: return false
    val proof = RootShell.read(
        "cmp -s ${RootShell.q(bundled)} /proc/$pid/exe && " +
            "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fxq ${RootShell.q(expectedConfig)}",
        timeoutMs = 5000
    )
    if (!proof.ok) return false
    val coreConfig = RootShell.read("cat ${RootShell.q(expectedConfig)}", timeoutMs = 3000)
    if (!coreConfig.ok || !RootUnderlayAdmission.generalRescan(
            coreConfig.out, com.niefigger.hub.bg.proto.ClashApiSecret.value)) return false
    recoveryCorePid(live.pid, live.mode.wire) == pid && RootBootInputs.matches(live.revision)
}.getOrDefault(false)
