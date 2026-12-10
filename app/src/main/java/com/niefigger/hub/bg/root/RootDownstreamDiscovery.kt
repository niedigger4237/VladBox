package com.niefigger.hub.bg.root

import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.bg.root.RootDaemon.DownstreamSnapshot
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs

/** Read-only downstream discovery. Applied state and refresh transactions remain in RootDaemon. */
internal fun RootDaemon.discoverRootDownstreams(
    mode: Mode, requireReliable: Boolean, ipv6: Boolean,
    allowIdleFastPath: Boolean, allowStartupEmptyFastPath: Boolean,
    internalInterfaces: Set<String>, ignoredInterfaces: () -> List<String>,
): DownstreamSnapshot? {
    // Boot-owned native sessions retain their selector-based configuration;
    // a saved global prefix must not bypass traffic after reboot/renumbering.
    val trackV6 = ipv6 && (mode == Mode.TUN || (mode in listOf(Mode.TUN2SOCKS, Mode.TPROXY, Mode.BPF2SOCKS) &&
        !DataStore.configurationStore.getBoolean("startOnBoot", false)))
    val blockV6 = !ipv6 && DataStore.rootDisableSystemIpv6
    fun emptySnapshot() = DownstreamSnapshot(emptyList(), emptyList(), trackV6, blockIpv6 = blockV6, serviceIpv6 = ipv6)
    val manual = if (mode == Mode.TUN) configuredTunInterfaces() else emptyList()
    val selectors = tetherSelectors().toMutableList()
    if (DataStore.tetherWifi) selectors += listOf("swlan+", "wifi+")
    val ignored = ignoredInterfaces()
    fun matches(name: String, selector: String): Boolean =
        if (selector.endsWith("+")) name.startsWith(selector.dropLast(1)) else name == selector
    if (manual.isEmpty() && selectors.isEmpty()) return emptySnapshot()
    // Preserve the existing short/full selection and individual time limits,
    // but avoid another su startup when the short dump has no active tether.
    val dump = RootShell.run(
        "if short=\$(timeout 5 dumpsys tethering --short) && printf '%s\\n' \"\$short\" | grep -Fq TetheredState; then " +
            "printf '%s\\n' \"\$short\"; else timeout 5 dumpsys tethering; fi",
        timeoutMs = 12_000,
    )
    val state = Regex("""^\s*([A-Za-z0-9_.-]{1,15})\s+-\s+TetheredState\s+-\s+lastError\s*=\s*0\s*$""")
    val recognizable = Regex("""(?:TetheredState|AvailableState|UnavailableState|LocalHotspotState|Tether state:)""", RegexOption.IGNORE_CASE)
    // Never mistake an unsupported active-interface line for a disconnect.
    val reliableDump = dump.ok && recognizable.containsMatchIn(dump.out) &&
        dump.out.lineSequence().none { " - TetheredState" in it && !state.matches(it) }
    if (requireReliable && !reliableDump) return null
    val active = if (dump.ok) dump.out.lineSequence()
        .mapNotNull { state.matchEntire(it)?.groupValues?.get(1) }.distinct().toList() else emptyList()
    val auto = if (dump.ok) active.filter { name -> selectors.any { matches(name, it) } } else emptyList()
    // No interface can be selected when both lists are empty. Only use
    // this shortcut after a reliable dump and for an already empty
    // applied snapshot; never skip WAN checks on a detach or attach.
    if (RootIdlePolling.skipEmptyRouteDump(
            requireReliable, allowIdleFastPath, dump.ok, manual.isEmpty(), auto.isEmpty(),
        )) return emptySnapshot()
    // On a fresh, cleaned startup with no manual or active downstreams,
    // there are no candidate interfaces for the WAN exclusion check.
    // Never use this shortcut for an attach/detach or an uncertain dump.
    if (allowStartupEmptyFastPath && !requireReliable && reliableDump && manual.isEmpty() && active.isEmpty()) {
        Logs.i("ROOT ${mode.wire} downstream: no active downstream at startup; route scan not needed")
        return emptySnapshot()
    }
    // Both families must succeed; a partial route dump cannot prove that an interface is not WAN.
    val routes = RootShell.run("ip -4 route show table all && ip -6 route show table all", timeoutMs = 5000)
    if (!routes.ok) {
        Logs.w("ROOT ${mode.wire}: cannot verify upstream interfaces; skipping unverified downstreams")
        return if (requireReliable) null else emptySnapshot()
    }
    val upstream = routes.out.lineSequence().filter { it.trimStart().startsWith("default ") }
        .flatMap { Regex("""\bdev\s+([A-Za-z0-9_.-]{1,15})(?:\s|$)""").findAll(it).map { match -> match.groupValues[1] } }
        .toSet()
    val result = (manual + auto).distinct().filter { name ->
        name !in internalInterfaces && name !in upstream && ignored.none { matches(name, it) }
    }
    if (!requireReliable) Logs.i("ROOT ${mode.wire} downstream: active=$active selected=$result upstream=$upstream dumpOk=${dump.ok} routesOk=${routes.ok}")
    if (!dump.ok) Logs.w("ROOT ${mode.wire}: Android tethering state unavailable; only verified manual downstreams can be used")
    if (!requireReliable && selectors.isNotEmpty() && result.isEmpty()) Logs.i("ROOT ${mode.wire}: no matching active downstream at startup")
    val names = result.sorted()
    if (names.isEmpty()) return emptySnapshot()
    val links = RootShell.run("ip -o link show && ip -4 -o addr show", timeoutMs = 5000)
    if (!links.ok) return if (requireReliable) null else DownstreamSnapshot(names, emptyList(), trackV6, blockIpv6 = blockV6, serviceIpv6 = ipv6)
    // Include the ifindex and IPv4 gateway/prefix: Android may recreate ap0 using the same name.
    val identity = RootTetherIdentity.parse(names, links.out)
    if (requireReliable && (names - manual.toSet()).any { name -> identity.none { it.substringAfter(':').substringBefore(':') == name } }) return null
    val prefixes = if (trackV6) TetherIpv6.discover(names.toSet())?.filter {
        // Only on-link subnets, never a broad upstream/global aggregate.
        it.subnet.substringAfterLast('/').toIntOrNull()?.let { bits -> bits in 64..128 } == true
    } else emptyList()
    if (prefixes == null && requireReliable) return null
    if (prefixes == null) Logs.w("ROOT ${mode.wire}: cannot discover downstream IPv6 prefixes")
    return DownstreamSnapshot(names, identity, trackV6, prefixes.orEmpty(), blockV6, ipv6)
}
