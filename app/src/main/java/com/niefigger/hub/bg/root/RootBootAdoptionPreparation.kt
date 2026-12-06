package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.BootSession
import com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot
import com.niefigger.hub.bg.root.RootDaemon.Mode

internal data class PreparedRootBootAdoption(val session: BootSession, val downstreams: DownstreamSnapshot?)

/** Called synchronously after monitor quiescence and session revalidation, under RootDaemon's monitor. */
internal fun RootDaemon.prepareRootBootAdoption(
    live: BootSession, managed: Boolean,
    adoptedGeneralUnderlay: (BootSession, JsonObject) -> Boolean,
): PreparedRootBootAdoption? {
    val config = RootShell.read("cat ${RootShell.q(live.configPath)}", timeoutMs = 3000)
    if (!config.ok) return null
    val daemon = runCatching {
        com.google.gson.JsonParser.parseString(config.out).asJsonObject
    }.getOrNull() ?: return null
    val network = runCatching { daemon.getAsJsonObject("network") }.getOrNull() ?: return null
    val ipv6 = network.get("enableIpv6")?.asBoolean == true
    val blocked = network.get("disableSystemIpv6")?.asBoolean == true
    // The autonomous configuration uses native selectors except for exact TUN
    // templates. Do not enable the app's exact-interface refresh mailbox.
    val observed = if (managed) resolveDownstreams(live.mode, requireReliable = true, ipv6 = ipv6) else null
    val actualTunNames = if (live.mode == Mode.TUN)
        network.getAsJsonArray("hotspotInterfaces")?.map { it.asString }?.sorted().orEmpty()
    else emptyList()
    val initial = if (!managed) null else if (live.mode == Mode.TUN) {
        if (observed != null && observed.names == actualTunNames) observed
        else DownstreamSnapshot(actualTunNames, emptyList(), ipv6, blockIpv6 = blocked, serviceIpv6 = ipv6)
    } else observed ?: DownstreamSnapshot(emptyList(), emptyList(), false,
        blockIpv6 = blocked, serviceIpv6 = ipv6)
    val health = sessionHealth(live.pid, live.mode.wire)
    if (!RootBootInputs.matches(live.revision)) return null
    val waiting = RootBootAdoptionPolicy.waiting(health, live.serviceControl) ?: return null
    val generalUnderlayEligible = managed && !waiting && adoptedGeneralUnderlay(live, daemon)
    val adopted = live.copy(waiting = waiting, generalUnderlayEligible = generalUnderlayEligible)
    return PreparedRootBootAdoption(adopted, initial)
}
