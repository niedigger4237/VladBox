package io.nekohasekai.sagernet.bg.root

import android.os.SystemClock
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import libcore.Libcore
import java.io.File

/**
 * Root supervisor: asteriskd (Asterisk4Magisk/asteriskd, GPL-3.0, built in CI as libasteriskd.so).
 * It starts the sing-box core, owns every iptables / policy-routing / TUN side effect of the root modes,
 * keeps them in sync with the network and removes them on stop or when the core dies.
 * The app only writes its JSON config (schema 7) and calls `asteriskd start|status|shutdown`.
 */
object RootDaemon {

    const val TUN_DEVICE = "asterisk0"
    private const val OWNER = "asteriskbox"
    private const val SCHEMA = 7

    private val libDir get() = SagerNet.application.applicationInfo.nativeLibraryDir
    val binary: File get() = RootBoot.exec(File(libDir, "libasteriskd.so"))
    val runDir get() = "${RootCore.BASE}/run"
    val configPath get() = "$runDir/config.json"
    val daemonConfigPath get() = "$runDir/asteriskd.json"
    val statePath get() = "$runDir/asteriskd.state"
    val logDir get() = RootRuntimeLayout.logs.absolutePath
    val logPath get() = "$logDir/asteriskd.log"

    enum class Mode(val wire: String) { TUN("tun"), TPROXY("tproxy"), TUN2SOCKS("tun2socks"), BPF2SOCKS("bpf2socks") }

    /** the helpers are built next to asteriskd and packaged as native libraries */
    val hevBinary: File get() = RootBoot.exec(File(libDir, "libhevtun.so"))
    val bpfBinary: File get() = RootBoot.exec(File(libDir, "libbpf2socks.so"))
    const val HEV_TUN_DEVICE = "hevtun0"
    private val matcherBinary: File get() = RootBoot.exec(File(libDir, "libbpf-matcher.so"))
    private const val FLOW_USERNAME = "__asterisk_flow_v1"

    private fun matcherAvailable(mode: Mode, ipv6: Boolean): Boolean {
        if (!DataStore.rootEbpfMatcher || mode !in listOf(Mode.TPROXY, Mode.TUN2SOCKS)) return false
        if (!File(libDir, "libbpf-matcher.so").isFile) {
            Logs.w("ROOT eBPF matcher: not packaged; using iptables")
            return false
        }
        // Isolated probe directory; never remove a supervisor-owned BPF object.
        val result = RootShell.run(
            "d=$(mktemp -d /sys/fs/bpf/niefigger_probe_XXXXXX) || exit 1; " +
                "trap 'rmdir \$d 2>/dev/null' EXIT; " +
                "${RootShell.q(matcherBinary)} --probe --json --bpf-dir \"\$d\" --ipv6 ${if (ipv6) 1 else 0}",
            timeoutMs = 8_000
        )
        Logs.i(if (result.ok) "ROOT eBPF matcher: enabled" else "ROOT eBPF matcher: unavailable; using iptables")
        return result.ok
    }

    // Only managed, bundled helper sessions opt in. Raw/external cores retain normal SOCKS5.
    private fun withFlowMetadata(json: String, token: String): String {
        val root = com.google.gson.JsonParser.parseString(json).asJsonObject
        val inbound = root.getAsJsonArray("inbounds").firstOrNull {
            it.isJsonObject && it.asJsonObject.get("tag")?.asString == "socks-in"
        }?.asJsonObject ?: error("Managed SOCKS helper inbound is missing")
        require(inbound.get("type")?.asString == "socks" &&
            inbound.get("listen")?.asString == "127.0.0.1" &&
            inbound.get("listen_port")?.asInt == DataStore.socksPort) { "Invalid private SOCKS helper inbound" }
        inbound.add("users", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("username", FLOW_USERNAME)
                addProperty("password", token)
            })
        })
        return gson.toJson(root)
    }

    private fun newFlowToken(): String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private val PHASE = Regex("\"phase\"\\s*:\\s*\"([a-z-]+)\"")
    private val gson = GsonBuilder().serializeNulls().setPrettyPrinting().create()

    private fun strings(list: List<String>) = JsonArray().also { a -> list.forEach { a.add(it) } }
    private fun ints(list: List<Int>) = JsonArray().also { a -> list.forEach { a.add(it) } }

    /** uids of the apps selected in "per-app proxy" (empty = no restriction) */
    fun appUids(): List<Int> {
        val pm = SagerNet.application.packageManager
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

    private val DEFAULT_BYPASS_CIDRS = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
        "192.0.0.0/24", "192.0.2.0/24", "192.88.99.0/24", "192.168.0.0/16",
        "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4",
        "255.255.255.255/32", "::/128", "::1/128", "::ffff:0:0/96", "100::/64",
        "64:ff9b::/96", "2001::/32", "2001:10::/28", "2001:20::/28", "2001:db8::/32",
        "2002::/16", "fc00::/7", "fe80::/10", "ff00::/8",
    )

    /** Interface selectors per tethering type, the same groups as Asterisk uses. */
    fun tetherSelectors(): List<String> {
        val l = LinkedHashSet<String>()
        if (DataStore.tetherWifi) l += listOf("wlan+", "ap+", "softap+")
        if (DataStore.tetherUsb) l += listOf("rndis+", "usb+", "ncm+")
        if (DataStore.tetherBluetooth) l += listOf("bnep+", "bt-pan+")
        if (DataStore.tetherEthernet) l += "eth+"
        DataStore.tetherCustom.split(',', '\n', ' ').map { it.trim() }.filter { it.isNotEmpty() }.forEach { l += it }
        return l.filter { Regex("[A-Za-z0-9_.\\-]+\\+?").matches(it) && it != "lo" }.take(32)
    }

    private val exactInterface = Regex("[A-Za-z0-9_.-]{1,15}")
    private val interfaceSelector = Regex("[A-Za-z0-9_.-]{1,15}\\+?")
    private val internalInterfaces = setOf("lo", TUN_DEVICE, HEV_TUN_DEVICE)

    private fun interfaceItems(value: String) =
        value.split(Regex("[,;\\s]+")).filter { it.isNotBlank() }.distinct()

    fun validTunInterfaces(value: String): Boolean = interfaceItems(value).let { items ->
        items.size <= 16 && items.all { exactInterface.matches(it) && it !in internalInterfaces }
    }

    fun validIgnoredInterfaces(value: String): Boolean = interfaceItems(value).let { items ->
        items.size <= 16 && items.all { interfaceSelector.matches(it) && it.removeSuffix("+") !in internalInterfaces }
    }

    fun configuredTunInterfaces(): List<String> {
        val value = DataStore.rootTunInterfaces
        require(validTunInterfaces(value)) { "Invalid ROOT TUN downstream interface name" }
        return interfaceItems(value)
    }

    internal data class DownstreamSnapshot(
        val names: List<String>,
        val identity: List<String>,
        val ipv6Enabled: Boolean = false,
        val ipv6Prefixes: List<TetherIpv6.Down> = emptyList(),
        val blockIpv6: Boolean = false,
        val serviceIpv6: Boolean = ipv6Enabled,
    ) {
        /**
         * asteriskd re-applies local addresses and interface-indexed TC/BPF
         * state on netlink events. Only changes to its published config need
         * a service restart. Managed TUN also has core-owned route exclusions;
         * retain its interface identity (ifindex) and canonical IPv4 subnets.
         */
        fun canRefreshNames(mode: Mode, observed: DownstreamSnapshot): Boolean =
            mode in listOf(Mode.TPROXY, Mode.TUN2SOCKS, Mode.BPF2SOCKS) && !blockIpv6 &&
                names != observed.names &&
                copy(names = emptyList(), identity = emptyList()) ==
                    observed.copy(names = emptyList(), identity = emptyList())

        fun requiresRestart(mode: Mode, observed: DownstreamSnapshot): Boolean {
            if (copy(identity = emptyList()) != observed.copy(identity = emptyList())) return true
            return mode == Mode.TUN &&
                RootTetherIdentity.routingIdentity(identity) != RootTetherIdentity.routingIdentity(observed.identity)
        }
    }

    // Android reports active downstreams explicitly; never guess from all wlan* devices.
    internal fun resolveDownstreams(
        mode: Mode, requireReliable: Boolean = false, ipv6: Boolean = false,
        allowIdleFastPath: Boolean = false,
        allowStartupEmptyFastPath: Boolean = false,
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

    // The native mailbox is scoped to the live, root-owned runtime directory.
    // Service Control requests additionally bind to the observed core and rule generation.
    private var hotTetherEnabled = false
    private var hotTetherServiceControl = false

    internal enum class TetherRefreshResult { APPLIED, FALLBACK, DEFERRED }

    @Synchronized
    internal fun tryRefreshTether(mode: Mode, applied: DownstreamSnapshot, observed: DownstreamSnapshot): TetherRefreshResult {
        if (!hotTetherEnabled || appliedDownstreams !== applied || !applied.canRefreshNames(mode, observed))
            return TetherRefreshResult.FALLBACK
        // A failed/ambiguous transaction must not override an automatic pause.
        val failure = if (hotTetherServiceControl) TetherRefreshResult.DEFERRED else TetherRefreshResult.FALLBACK
        val entries = observed.names.map { name ->
            val index = observed.identity.mapNotNull { item ->
                val fields = item.split(':', limit = 3)
                if (fields.size == 3 && fields[1] == name) fields[0].toLongOrNull() else null
            }.distinct().singleOrNull()?.takeIf { it in 1..4294967295L } ?: return failure
            if (!exactInterface.matches(name) || name in internalInterfaces) return failure
            "$name:$index"
        }
        val before = control("status", 5000, telemetry = true) ?: return failure
        if (RootHealth.parse(before, OWNER, startedSupervisorPid.takeIf { it > 0 }, mode.wire) != RootHealth.RUNNING) return failure
        val snapshot = RootHealth.snapshot(before) ?: return failure
        val pid = snapshot.get("supervisorPid")?.asInt?.takeIf { it > 0 } ?: return failure
        val cycle = if (hotTetherServiceControl) {
            val core = snapshot.get("corePid")?.takeUnless { it.isJsonNull }?.asInt?.takeIf { it > 0 } ?: return failure
            val rules = snapshot.get("rules")?.takeIf { it.isJsonObject }?.asJsonObject ?: return failure
            val generation = rules.get("generation")?.asString?.takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) } ?: return failure
            if (rules.get("active")?.asBoolean != true) return failure
            listOf(core.toString(), generation)
        } else emptyList()
        val token = newFlowToken()
        val request = "$runDir/nf-tether-request"
        val ack = "$runDir/nf-tether-ack"
        val temp = "$request.new"
        val payload = (listOf(pid.toString(), token) + cycle + entries).joinToString(" ")
        val publish = RootShell.run("set -e", "umask 077",
            "rm -f ${RootShell.q(ack)} ${RootShell.q(temp)}",
            "printf '%s\\n' ${RootShell.q(payload)} > ${RootShell.q(temp)}",
            "chmod 600 ${RootShell.q(temp)}",
            "mv -f ${RootShell.q(temp)} ${RootShell.q(request)}", timeoutMs = 5000)
        try {
            if (!publish.ok) return failure
            // Status wakes the supervisor's normal reactor; it handles the request
            // outside the control callback and writes a nonce-bound acknowledgement.
            val deadline = SystemClock.elapsedRealtime() + 12000L
            while (SystemClock.elapsedRealtime() < deadline) {
                val status = control("status", 5000, telemetry = true)
                // A matching ACK is authoritative even if a pause followed commit.
                val response = RootShell.read("cat ${RootShell.q(ack)} 2>/dev/null", timeoutMs = 3000)
                if (response.ok && response.out == "$token applied") {
                    appliedDownstreams = observed
                    Logs.i("ROOT ${mode.wire}: downstream rules refreshed without restarting core")
                    return TetherRefreshResult.APPLIED
                }
                if (response.ok && response.out == "$token deferred") return TetherRefreshResult.DEFERRED
                if (response.ok && response.out == "$token rejected") return failure
                if (RootHealth.parse(status, OWNER, pid, mode.wire) != RootHealth.RUNNING) return failure
                Thread.sleep(if (hotTetherServiceControl) 500L else 250L)
            }
            return failure
        } finally {
            RootShell.run("rm -f ${RootShell.q(request)} ${RootShell.q(temp)} ${RootShell.q(ack)}", timeoutMs = 3000)
        }
    }

    @Volatile internal var appliedDownstreams: DownstreamSnapshot? = null
        private set
    @Volatile internal var startedWaiting = false
        private set
    @Volatile internal var startedSupervisorPid = 0
        private set

    internal fun isRunning(): Boolean = health() == RootHealth.RUNNING

    // Never treat an inaccessible control socket, su timeout, or malformed
    // response as a confirmed crash. Paused service-control sessions are not failures.
    internal fun health(): RootHealth = RootHealth.parse(control("status", 5000, telemetry = true), OWNER)

    /** A power hint may target only the currently running owned native cycle. */
    internal fun recoveryCorePid(pid: Int, mode: String): Int? = runCatching {
        if (pid <= 0) return@runCatching null
        val result = control("status", 3000, telemetry = true) ?: return@runCatching null
        if (RootHealth.parse(result, OWNER, pid, mode) != RootHealth.RUNNING) return@runCatching null
        RootHealth.snapshot(result)?.get("corePid")?.takeUnless { it.isJsonNull }
            ?.asInt?.takeIf { it > 0 }
    }.getOrNull()

    internal fun sessionHealth(pid: Int, mode: String): RootHealth =
        RootHealth.parse(control("status", 5000, telemetry = true), OWNER,
            expectedPid = pid.takeIf { it > 0 }, expectedMode = mode)

    internal data class BootSession(
        val pid: Int, val mode: Mode, val waiting: Boolean,
        val serviceControl: Boolean, val configPath: String, val revision: String,
        val generalUnderlayEligible: Boolean = false,
    )

    internal fun bootSnapshotRevision(profileId: Long): String? = runCatching {
        if (!RootBoot.adoptionEnabled() || profileId <= 0 ||
            DataStore.selectedProxy != profileId || DataStore.currentProfile != profileId) return null
        val bootDir = File(RootBoot.bootConfigPath).parentFile ?: return null
        val marker = File(bootDir, "ready")
        val revisionFile = File(bootDir, "input-revision")
        val result = RootShell.read(
            "test -s ${RootShell.q(marker)} && cat ${RootShell.q(revisionFile)}", timeoutMs = 3000)
        result.out.trim().takeIf { result.ok && RootBootInputs.matches(it) }
    }.getOrNull()

    /** An autonomous session must be ours by owner AND process command line.
     * Never infer a session from a stored preference or a stale state file. */
    internal fun bootSession(profileId: Long): BootSession? = runCatching {
        if (!DataStore.configurationStore.getBoolean("startOnBoot", false) ||
            profileId <= 0 || DataStore.selectedProxy != profileId ||
            DataStore.currentProfile != profileId) return null
        val mode = when (DataStore.serviceMode) {
            io.nekohasekai.sagernet.Key.MODE_ROOT_TUN -> Mode.TUN
            io.nekohasekai.sagernet.Key.MODE_ROOT_TPROXY -> Mode.TPROXY
            io.nekohasekai.sagernet.Key.MODE_ROOT_TUN2SOCKS -> Mode.TUN2SOCKS
            io.nekohasekai.sagernet.Key.MODE_ROOT_BPF2SOCKS -> Mode.BPF2SOCKS
            else -> return null
        }
        val result = control("status", 5000, telemetry = true) ?: return null
        val health = RootHealth.parse(result, OWNER, expectedMode = mode.wire)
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
        if (document.get("owner").asString != OWNER ||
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

    /** Optional, read-only proof for expanding observation after boot adoption.
     * A staged executable can differ from the installed APK after an update.
     * Compare the running image, not a saved core selection or path alone. */
    private fun adoptedGeneralUnderlay(live: BootSession, daemon: com.google.gson.JsonObject): Boolean = runCatching {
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
                coreConfig.out, io.nekohasekai.sagernet.bg.proto.ClashApiSecret.value)) return false
        recoveryCorePid(live.pid, live.mode.wire) == pid && RootBootInputs.matches(live.revision)
    }.getOrDefault(false)

    /** Transfer autonomous downstream ownership only after a verified discovery.
     * No start, shutdown, publication, or log truncation is performed here. */
    @Synchronized
    internal fun adoptBoot(profileId: Long, managed: Boolean): BootSession? {
        val candidate = bootSession(profileId) ?: return null
        if (!RootBoot.quiesceMonitor()) return null
        // The monitor may have completed a replacement before releasing its lock.
        val live = bootSession(profileId) ?: return null
        if (candidate.revision != live.revision || candidate.mode != live.mode) return null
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
        hotTetherEnabled = false
        hotTetherServiceControl = adopted.serviceControl
        appliedDownstreams = initial
        startedWaiting = adopted.waiting
        startedSupervisorPid = adopted.pid
        startLogForward(adopted.mode)
        Logs.i("ROOT boot adoption: supervisor pid=${adopted.pid} mode=${adopted.mode.wire} waiting=${adopted.waiting}")
        return adopted
    }

    // Read-only PID hint from the pinned asteriskd control snapshot.
    internal fun memoryCoreProcess(): RootMemoryPolicy.Process? =
        RootMemoryPolicy.process(control("status", 3000, telemetry = true), OWNER)

    // Use the same lock as shutdown so a late watchdog cannot reinstall rules
    // after the session has been invalidated. Identity distinguishes restarts
    // whose downstream names and addresses happen to be unchanged.
    @Synchronized
    internal fun reconcileTetherRules(mode: Mode, applied: DownstreamSnapshot, observed: DownstreamSnapshot?,
                                      expectedPid: Int = startedSupervisorPid) {
        val repairForward = mode == Mode.TUN && observed != null &&
            !applied.requiresRestart(mode, observed) && applied.names.isNotEmpty()
        if (!applied.blockIpv6 && !repairForward) return
        // One fresh health check under the shutdown lock, not a cached result.
        if (expectedPid <= 0 || startedSupervisorPid != expectedPid || appliedDownstreams !== applied ||
            sessionHealth(expectedPid, mode.wire) != RootHealth.RUNNING) return
        if (applied.blockIpv6) {
            val names = (applied.names + observed?.names.orEmpty()).distinct()
            if (!RootTetherIpv6Guard.ensure(names)) Logs.w("ROOT tether IPv6 guard: reconciliation failed")
        }
        if (repairForward && !RootTunForwarding.ensure(applied.names, applied.ipv6Enabled))
            Logs.w("ROOT TUN forwarding: reconciliation pending")
    }

    private fun managedTunInbound(root: JsonObject): JsonObject? = root.getAsJsonArray("inbounds")?.firstOrNull {
            it.isJsonObject && it.asJsonObject.get("type")?.asString == "tun" &&
                it.asJsonObject.get("interface_name")?.asString == TUN_DEVICE
        }?.asJsonObject

    private fun withTunDownstreams(json: String, snapshot: DownstreamSnapshot?): String {
        val root = com.google.gson.JsonParser.parseString(json).asJsonObject
        val inbound = managedTunInbound(root) ?: return json
        val names = snapshot?.names.orEmpty()
        inbound.add("include_interface", strings(listOf("lo") + names))
        if (names.isNotEmpty()) {
            // Keep DHCP broadcast and the actual local downstream subnet out of the
            // native TUN route table. Do not bypass all private ranges or replace SRS.
            val existing = inbound.get("route_exclude_address")?.let { field ->
                if (field.isJsonArray) field.asJsonArray.map { it.asString } else listOf(field.asString)
            }.orEmpty()
            val local = snapshot?.identity.orEmpty().mapNotNull {
                RootTetherIdentity.ipv4Network(it.substringAfter(':').substringAfter(':'))
            }
            val ipv6 = inbound.getAsJsonArray("address")?.any { ':' in it.asString } == true
            val added = listOf("255.255.255.255/32", "169.254.0.0/16", "224.0.0.0/24") +
                local + if (ipv6) listOf("fe80::/10", "ff02::/16") +
                    snapshot?.ipv6Prefixes.orEmpty().map { it.subnet } else emptyList()
            inbound.add("route_exclude_address", strings((existing + added).distinct()))
            Logs.i("ROOT TUN: local tether route exclusions=${added.distinct()}")
        }
        return gson.toJson(root)
    }

    private fun ignoredInterfaces(): List<String> {
        val value = DataStore.rootIgnoredInterfaces
        require(validIgnoredInterfaces(value)) { "Invalid ROOT ignored interface selector" }
        return interfaceItems(value)
    }

    // The effective config (including raw/custom profiles) is the single source of truth
    // for offload preparation. Do not re-scan network addresses at startup.
    private fun tunInterfacesFromConfig(json: String): List<String> {
        val root = com.google.gson.JsonParser.parseString(json).asJsonObject
        val inbound = root.getAsJsonArray("inbounds")?.firstOrNull {
            it.isJsonObject && it.asJsonObject.get("type")?.asString == "tun" &&
                it.asJsonObject.get("interface_name")?.asString == TUN_DEVICE
        }?.asJsonObject ?: return emptyList()
        val field = inbound.get("include_interface") ?: return emptyList()
        val names = if (field.isJsonArray) field.asJsonArray.map { it.asString }
            else if (field.isJsonPrimitive) listOf(field.asString) else emptyList()
        return names.filter { exactInterface.matches(it) && it !in internalInterfaces }.distinct()
    }

    fun buildConfig(mode: Mode, corePath: String, tproxyPort: Int, ipv6: Boolean, singBoxConfig: String, flowToken: String? = null, matcher: Boolean = false, downstreams: List<String>? = null, downstreamIpv6: List<String> = emptyList(), serviceControl: JsonObject = ServiceControl.toJson(), tetherDnsHijack: Boolean = false, gatewayDnsPort: Int? = null): String {
        require(gatewayDnsPort == null || (mode == Mode.TUN2SOCKS && tetherDnsHijack && downstreams != null &&
            gatewayDnsPort in 1024..65535)) { "Invalid HEV gateway DNS config" }
        val root = JsonObject()
        root.addProperty("schemaVersion", SCHEMA)
        root.addProperty("owner", OWNER)
        root.addProperty("coreType", "sing-box")
        root.addProperty("coreExecutablePath", corePath)
        root.addProperty("coreConfigPath", configPath)
        root.addProperty("statePath", statePath)
        root.addProperty("logPath", logPath)
        root.addProperty("mode", mode.wire)

        root.add("core", JsonObject().apply {
            addProperty("workingDirectory", runDir)
            addProperty("readinessTimeoutMilliseconds", 15000)
            add("ageSecretKey", JsonNull.INSTANCE)
        })

        // TUN mode: asteriskd requires the plain "global" policy, sing-box's auto_route/auto_redirect does the routing
        val perApp = mode != Mode.TUN && DataStore.proxyApps
        val uids = if (perApp) appUids() else emptyList()
        root.add("network", JsonObject().apply {
            addProperty("enableIpv6", ipv6)
            addProperty("disableSystemIpv6", !ipv6 && DataStore.rootDisableSystemIpv6)
            addProperty("enableLocalDns", false)
            // Optional extension: only emit for an eligible patched native mode.
            if (tetherDnsHijack) addProperty("nfTetherDnsHijack", true)
            if (gatewayDnsPort != null) addProperty("nfHevGatewayDnsPort", gatewayDnsPort)
            addProperty("enableFakeDns", false)
            add("fakeDnsIpv4Pool", JsonNull.INSTANCE)
            val ignored = if (mode == Mode.TUN) emptyList() else ignoredInterfaces()
            add("ignoredInterfaces", strings(ignored))
            add("virtualInterfaces", strings(if (mode == Mode.TUN2SOCKS) listOf(HEV_TUN_DEVICE) else emptyList()))
            val shared = if (mode == Mode.TUN) tunInterfacesFromConfig(singBoxConfig) else downstreams ?: tetherSelectors()
            add("hotspotInterfaces", strings(shared.also { Logs.i("hotspotInterfaces: $it") }))
            add("proxyPrivateCidrs", strings(emptyList()))
            // as in AsteriskBOX: private/local ranges are never captured, otherwise hotspot clients lose DHCP/gateway
            // traffic (their Wi-Fi drops); TUN mode leaves it to sing-box auto_route
            val localTetherV6 = if (mode in listOf(Mode.TUN2SOCKS, Mode.TPROXY, Mode.BPF2SOCKS) && ipv6 && downstreams != null)
                downstreamIpv6 else emptyList()
            if (localTetherV6.isNotEmpty()) Logs.i("ROOT ${mode.wire}: local tether IPv6 exclusions=$localTetherV6")
            add("bypassPrivateCidrs", strings(if (mode == Mode.TUN) emptyList() else
                (DEFAULT_BYPASS_CIDRS.filter { ipv6 || ':' !in it } + localTetherV6).distinct()))
            add("appPolicy", JsonObject().apply {
                addProperty(
                    "mode",
                    if (!perApp || uids.isEmpty()) "global" else if (DataStore.bypass) "blacklist" else "whitelist"
                )
                add("uids", ints(if (perApp) uids else emptyList()))
                add("bypassUids", ints(if (mode == Mode.TUN) emptyList() else listOf(android.os.Process.myUid())))
                add("directCidrPathV4", JsonNull.INSTANCE)
                add("directCidrPathV6", JsonNull.INSTANCE)
            })
        })

        root.add("modeOptions", JsonObject().apply {
            if (mode == Mode.TPROXY) addProperty("transparentPort", tproxyPort) else add("transparentPort", JsonNull.INSTANCE)
            if (mode == Mode.TUN) addProperty("tunnelName", TUN_DEVICE) else add("tunnelName", JsonNull.INSTANCE)
        })
        root.add("matcher", if (matcher) JsonObject().apply {
            addProperty("executablePath", matcherBinary.absolutePath)
        } else JsonNull.INSTANCE)
        root.add("helper", when (mode) {
            Mode.TUN2SOCKS -> JsonObject().apply {
                addProperty("type", "hev-socks5-tunnel")
                addProperty("executablePath", hevBinary.absolutePath)
                addProperty("socksHost", "127.0.0.1")
                addProperty("socksPort", DataStore.socksPort)
                if (flowToken != null) addProperty("flowMetadataToken", flowToken)
                addProperty("tunnelName", HEV_TUN_DEVICE)
                addProperty("mtu", DataStore.mtu.coerceIn(1280, 65535))
                addProperty("ipv4Address", "198.18.0.1")
                if (ipv6) addProperty("ipv6Address", "fc00:18::1") else add("ipv6Address", JsonNull.INSTANCE)
                addProperty("multiQueue", DataStore.rootHevMultiQueue)
                addProperty("tcpFastOpen", DataStore.rootHevTcpFastOpen)
                addProperty("tcpReadWriteTimeoutMilliseconds", 300000)
                addProperty("udpReadWriteTimeoutMilliseconds", 60000)
            }
            Mode.BPF2SOCKS -> JsonObject().apply {
                addProperty("type", "bpf2socks")
                addProperty("executablePath", bpfBinary.absolutePath)
                addProperty("bridgeListenAddress", "0.0.0.0")
                addProperty("bridgePort", DataStore.bpfBridgePort)
                addProperty("socksHost", "127.0.0.1")
                addProperty("socksPort", DataStore.socksPort)
                if (flowToken != null) addProperty("flowMetadataToken", flowToken)
                addProperty("workerCount", 0)
                addProperty("tcpBufferSize", 0)
                addProperty("maxTcpSessions", 4096)
                addProperty("connectTimeoutMilliseconds", 10000)
                addProperty("tcpIdleTimeoutMilliseconds", 300000)
                addProperty("udpSocketBufferSize", 262144)
                addProperty("udpBatchSize", 32)
                addProperty("maxUdpSessions", 4096)
                addProperty("maxUdpBindings", 16384)
                addProperty("udpIdleTimeoutMilliseconds", 60000)
                addProperty("maxUdpPendingBytes", 4194304)
                addProperty("dnsTransactionTimeoutMilliseconds", 5000)
            }
            else -> JsonNull.INSTANCE
        })

        // Without a native recovery pause contract, a retained WireGuard
        // core could keep running recovery during an intentional policy STOP.
        val nativeServiceControl = serviceControl.deepCopy()
        nativeServiceControl.remove("nfFullCycle")
        if (RootServiceControlCyclePolicy.requiresFullCycle(
                mode != Mode.TUN, nativeServiceControl.get("enabled")?.asBoolean == true, singBoxConfig))
            nativeServiceControl.addProperty("nfFullCycle", true)
        root.add("serviceControl", nativeServiceControl)
        root.add("dnsEnhancement", JsonNull.INSTANCE)
        root.add("runtimeEventReceiver", JsonNull.INSTANCE)
        return gson.toJson(root) + "\n"
    }

    val coreLogPath get() = "$logDir/sing-box.log"

    /** makes the root core write its log to a file the app can forward into its log screen */
    private fun withLogFile(json: String): String = try {
        val o = com.google.gson.JsonParser.parseString(json).asJsonObject
        val log = if (o.has("log") && o.get("log").isJsonObject) o.getAsJsonObject("log") else JsonObject().also { o.add("log", it) }
        log.addProperty("output", coreLogPath)
        log.addProperty("timestamp", true)
        gson.toJson(o)
    } catch (e: Exception) { json }

    @Volatile private var tailer: Thread? = null
    private var logWakeup: RootLogWakeup? = null
    @Volatile private var tunDiagnostics: Thread? = null

    // Read-only, bounded snapshots; no probes are transmitted and no firewall is modified.
    // Never log the full core config: it contains credentials.
    private fun startTunDiagnostics(snapshot: DownstreamSnapshot, ipv6: Boolean) {
        stopTunDiagnostics()
        if (tunDiagnostics?.isAlive == true) return
        val names = snapshot.names.filter { exactInterface.matches(it) && it !in internalInterfaces }
        tunDiagnostics = Thread({
            val self = Thread.currentThread()
            fun active() = !self.isInterrupted && tunDiagnostics === self
            fun capture(label: String, command: String) {
                if (!active()) return
                // Each command has its own bound and reports failure separately.
                val result = RootShell.run(command, timeoutMs = 4000L)
                if (!active()) return
                Logs.i("ROOT TUN diagnostic [$label] rc=${result.code}")
                val redactor = io.nekohasekai.sagernet.ktx.LogRedactor.Stream()
                result.out.lineSequence().take(180).forEach { line ->
                    val safe = redactor.redact(line)
                    if (active() && line.isNotBlank()) Logs.i("ROOT TUN diagnostic [$label] ${safe.take(1000)}")
                }
                if (result.out.lineSequence().count() > 180) Logs.i("ROOT TUN diagnostic [$label] output truncated")
                if (result.err.isNotBlank()) Logs.w("ROOT TUN diagnostic [$label] ${result.err.take(500)}")
            }
            try {
                if (!active()) return@Thread
                Logs.i("ROOT TUN diagnostic: begin downstream=$names")
                fun hotspotState(label: String) {
                    capture("$label links", "ip -o link show | sed -E 's/([[:xdigit:]]{2}:){5}[[:xdigit:]]{2}/[MAC]/g'")
                    capture("$label addresses", "ip -4 -o addr show")
                    capture("$label tether", "dumpsys tethering | grep -iE 'TetheredState|AvailableState|UnavailableState|LocalHotspotState|Tether state:|offload.*(started|stopped|enabled|disabled)' | head -n 60")
                    capture("$label Wi-Fi events", "logcat -d -t 1500 -v brief -s SoftApManager WifiNative IpServer DhcpServer DhcpClient 2>/dev/null | grep -iE 'state|fail|disconnect|connect|DHCP|interface|lease' | sed -E 's/([[:xdigit:]]{2}:){5}[[:xdigit:]]{2}/[MAC]/g' | grep -ivE 'ssid|password|passphrase|credential|preSharedKey' | tail -n 40")
                }
                hotspotState("initial")
                capture("forwarding", "echo ip_forward; cat /proc/sys/net/ipv4/ip_forward; echo rp_filter; cat /proc/sys/net/ipv4/conf/all/rp_filter; echo tether_offload_disabled; settings get global tether_offload_disabled")
                capture("IPv4 rules", "ip -4 rule show")
                capture("IPv4 routes", "ip -4 route show table all")
                if (ipv6) {
                    capture("IPv6 rules", "ip -6 rule show")
                    capture("IPv6 routes", "ip -6 route show table all")
                }
                capture("filter", "iptables -w 1 -t filter -L -n -v -x")
                capture("nat", "iptables -w 1 -t nat -L -n -v -x")
                capture("mangle", "iptables -w 1 -t mangle -L -n -v -x")
                capture("offload", "dumpsys tethering | grep -iE 'offload|TetheredState|LocalHotspotState|current upstream' | head -n 80")
                for (name in names) {
                    val dev = RootShell.q(name)
                    capture("$name TC ingress", "tc -s filter show dev $dev ingress")
                    capture("$name TC egress", "tc -s filter show dev $dev egress")
                    capture("$name client routes", "ip -4 neigh show dev $dev | awk '/lladdr/ {print \$1}' | head -n 8 | while read -r client; do echo client=\$client; ip -4 route get 1.1.1.1 from \"\$client\" iif $dev; ip -4 route get \"\$client\"; done")
                }
                val devices = names + TUN_DEVICE
                repeat(2) { index ->
                    if (!active()) return@Thread
                    for (name in devices) {
                        val dev = RootShell.q(name)
                        capture("counters ${index + 1} $name", "ip -s link show dev $dev | sed '/link\\//d'")
                    }
                    if (index == 0) Thread.sleep(5000L)
                }
                hotspotState("after traffic")
                if (active()) Logs.i("ROOT TUN diagnostic: complete")
            } catch (_: InterruptedException) {
                // Normal service shutdown.
            } catch (e: Exception) {
                if (active()) Logs.w("ROOT TUN diagnostic failed: ${e.javaClass.simpleName}")
            }
        }, "root-tun-diagnostics").apply { isDaemon = true }
        try {
            tunDiagnostics?.start()
        } catch (_: OutOfMemoryError) {
            tunDiagnostics = null
            android.util.Log.w("RootDaemon", "ROOT TUN diagnostics disabled: thread resources exhausted")
        }
    }

    private fun stopTunDiagnostics() {
        val old = tunDiagnostics ?: return
        old.interrupt()
        // Retain a still-live reference: never spawn a second diagnostic thread.
        if (old !== Thread.currentThread()) {
            try { old.join(750L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        if (!old.isAlive) tunDiagnostics = null
    }

    /** forwards core/daemon log lines into the in-app log (Logs -> niefigger.log) while the service runs */
    @Synchronized
    fun startLogForward(mode: Mode? = null) {
        stopLogForward()
        if (tailer?.isAlive == true) {
            android.util.Log.w("RootDaemon", "ROOT log forwarding deferred: previous reader still closing")
            return
        }
        val files = listOf(coreLogPath, logPath, "$logDir/error.log") +
            if (mode == Mode.TUN2SOCKS) listOf("$logDir/tun2socks.log") else emptyList()
        val wakeup = RootLogWakeup(logDir, files.map { File(it).name }.toSet())
        logWakeup = wakeup
        tailer = Thread({
            val offsets = HashMap<String, Long>()
            val identities = HashMap<String, String>()
            val redactors = HashMap<String, io.nekohasekai.sagernet.ktx.LogRedactor.Stream>()
            try {
                wakeup.start()
                val self = Thread.currentThread()
                val pending = HashMap<String, ByteArray>()
                val discard = HashSet<String>()
                var idlePolls = 0
                var failedPolls = 0
                fun active() = !self.isInterrupted && tailer === self
                while (active()) {
                    val chunks = RootLogReader.read(files, offsets, identities)
                    if (!active()) break
                    var received = false
                    if (chunks != null) for (frame in chunks) {
                        if (!active()) break
                        val f = frame.path
                        val inode = frame.inode
                        val start = frame.start
                        if (inode != identities[f] || start != (offsets[f] ?: 0L)) {
                            pending.remove(f)
                            discard.remove(f)
                            redactors.remove(f)
                        }
                        identities[f] = inode
                        val chunk = frame.bytes
                        offsets[f] = start + chunk.size
                        if (chunk.isEmpty()) continue
                        received = true
                        var data = (pending.remove(f) ?: ByteArray(0)) + chunk
                        if (f in discard) {
                            val firstEnd = data.indexOf(10.toByte())
                            if (firstEnd < 0) continue
                            discard.remove(f)
                            data = data.copyOfRange(firstEnd + 1, data.size)
                        }
                        val end = data.indexOfLast { it == 10.toByte() } + 1
                        if (end > 0) {
                            val redactor = redactors.getOrPut(f) { io.nekohasekai.sagernet.ktx.LogRedactor.Stream() }
                            String(data, 0, end, Charsets.UTF_8).lineSequence().forEach {
                                // Feed even filtered lines into the stateful redactor.
                                val safe = redactor.redact(it)
                                if (active() && it.isNotBlank() && (!f.endsWith("/tun2socks.log") || "flow metadata" in it))
                                    Libcore.nekoLogPrintln(safe)
                            }
                        }
                        val remainder = data.copyOfRange(end, data.size)
                        if (remainder.size <= 65536) pending[f] = remainder
                        else {
                            discard += f
                            if (active()) Libcore.nekoLogPrintln("[oversized native diagnostic omitted]")
                        }
                    }
                    // Diagnostic polling must not worsen process/thread exhaustion.
                    // Keep offsets on failures; retry without losing unread lines.
                    failedPolls = if (chunks != null) 0 else (failedPolls + 1).coerceAtMost(5)
                    idlePolls = RootIdlePolling.nextLogIdlePolls(idlePolls, chunks != null, received)
                    // Backlog must drain even if the writer has gone quiet.
                    // Event bursts never bypass the failure or active-read cadence.
                    val waitMs = RootLogWakeupPolicy.delayMs(failedPolls, received, idlePolls, wakeup.hasEvents)
                    if (failedPolls > 0 || received) {
                        Thread.sleep(waitMs)
                    } else {
                        wakeup.awaitChange(waitMs)
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                Logs.w("log forward stopped: $e")
            } catch (_: OutOfMemoryError) {
                android.util.Log.w("RootDaemon", "ROOT log forwarding stopped: resources exhausted")
            } finally {
                wakeup.close()
            }
        }, "root-log-forward").apply { isDaemon = true }
        try {
            tailer?.start()
        } catch (_: OutOfMemoryError) {
            tailer = null
            logWakeup = null
            wakeup.close()
            android.util.Log.w("RootDaemon", "ROOT log forwarding disabled: thread resources exhausted")
        }
    }

    @Synchronized
    fun stopLogForward() {
        val old = tailer
        val observer = logWakeup
        logWakeup = null
        old?.interrupt()
        observer?.close()
        // A cancelled reader may still be returning from root I/O.
        // Keep the handle until it exits so quick profile switches cannot
        // accumulate root-log-forward threads.
        if (old != null && old !== Thread.currentThread()) {
            try { old.join(750L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        if (old?.isAlive != true) tailer = null
    }

    /**
     * Writes the configs, starts asteriskd and waits until the core is up.
     * @return null on success, otherwise a readable error
     */
    fun start(mode: Mode, core: RootCore.Active, singBoxConfig: String, tproxyPort: Int, ipv6: Boolean, managed: Boolean = false,
              serviceControl: JsonObject = ServiceControl.toJson(), monitorOnly: Boolean = false,
              manageDnsCache: Boolean = false, dnsCacheScope: String? = null,
              allowAutonomousBoot: Boolean = true, bootInputRevision: String? = null,
              serviceHandoff: String? = null, dnsCacheStorageScope: String? = null): String? {
        if (monitorOnly && !ServiceControl.hasStartRule(serviceControl))
            return "Service Control requires at least one valid start condition"
        if (serviceHandoff != null && !RootShutdownHandoff.validToken(serviceHandoff))
            return "Invalid Service Control handoff"
        startedWaiting = false
        startedSupervisorPid = 0
        hotTetherEnabled = false
        hotTetherServiceControl = false
        val startedAt = SystemClock.elapsedRealtime()
        var lastMark = startedAt
        fun mark(stage: String) {
            val now = SystemClock.elapsedRealtime()
            Logs.i("ROOT daemon startup: $stage ${now - lastMark} ms (total ${now - startedAt} ms)")
            lastMark = now
        }
        // Validate APK files, not copies under /data/adb which the app UID cannot stat.
        if (!File(libDir, "libasteriskd.so").isFile) return "libasteriskd.so is not part of this build"
        if (mode == Mode.TUN2SOCKS && !File(libDir, "libhevtun.so").isFile) return "libhevtun.so (hev-socks5-tunnel) is not part of this build"
        if (mode == Mode.BPF2SOCKS && !File(libDir, "libbpf2socks.so").isFile) return "libbpf2socks.so is not part of this build"

        preparePrivateRuntime()?.let { return it }
        if (!RootBoot.quiesceMonitor()) return "Autonomous ROOT monitor did not release ownership"
        mark("boot monitor handoff")
        if (!TetherVpn.prepareForRoot()) return "Previous VPN tether recovery is not confirmed"
        mark("VPN tether recovery")
        RootBoot.stage()?.let { return it }
        mark("boot staging")
        // Never replace a live supervisor's configuration or truncate its logs.
        // The successful handoff above wrote this boot's manual-owner marker
        // and drained the monitor lock. Staging does not remove that marker.
        // Do not repeat the same root transaction within this startup.
        if (!shutdownVerified(forStartup = true, monitorAlreadyQuiesced = true)) return "Previous ROOT supervisor did not shut down cleanly"
        mark("cleanup previous daemon")
        // A missing supervisor socket can still require native reconciliation.
        // Never change a cache file on that weaker evidence.
        val systemDnsConfig = RootSystemDnsPolicy.apply(singBoxConfig, managed, core.bundled, android.os.Build.VERSION.SDK_INT)
        if (systemDnsConfig != singBoxConfig)
            Logs.i("ROOT System DNS: managed Android network DNS enabled")
        val cacheConfig = if (managed && manageDnsCache &&
            cleanupEvidence() in listOf(RootCleanupEvidence.STOPPED, RootCleanupEvidence.NO_STATE)) {
            RootPersistentDnsCache.prepare(systemDnsConfig, if (core.bundled) dnsCacheScope else null, dnsCacheStorageScope)
        } else systemDnsConfig
        val useFlow = managed && core.patched && DataStore.rootFlowMetadata &&
            mode in listOf(Mode.TUN2SOCKS, Mode.BPF2SOCKS)
        val flowToken = if (useFlow) newFlowToken() else null
        val bootRequested = DataStore.configurationStore.getBoolean("startOnBoot", false)
        val bootEnabled = bootRequested && allowAutonomousBoot
        if (bootRequested && !allowAutonomousBoot)
            Logs.w("ROOT boot: external plugin profiles require the Android app; autonomous startup is not armed")
        // Preview trial: ordinary managed IPv4 HEV sessions only.
        // Boot, Service Control and dual-stack remain on the previous path.
        val gatewayEligible = false // Experimental tether DNS interception is suspended.
        // An explicit root-owned reservation is required for the marked test.
        // Native admission validates permissions, identity, contents and conflicts again.
        val leasePath = RootShell.q("$runDir/nf-hev-ctmark-lease")
        val gatewayTrial = gatewayEligible && RootShell.run(
            "test ! -L $leasePath && test -f $leasePath && test \"$(stat -c %u:%a $leasePath)\" = 0:600 && grep -Fxq 'NF_HEV_CTMARK_V1 0x00800000' $leasePath",
            timeoutMs = 3000
        ).ok
        if (gatewayEligible && !gatewayTrial)
            Logs.i("ROOT HEV gateway DNS trial: no explicit connmark reservation; using non-local DNS path")
        val verifiedGatewayDownstreams = if (gatewayTrial)
            resolveDownstreams(mode, requireReliable = true, ipv6 = ipv6) else null
        val dynamicDownstreams = verifiedGatewayDownstreams ?: if (managed && (mode != Mode.TUN ||
            managedTunInbound(com.google.gson.JsonParser.parseString(singBoxConfig).asJsonObject) != null))
            resolveDownstreams(mode, ipv6 = ipv6, allowStartupEmptyFastPath = true) else null
        val baseConfig = when {
            managed && mode == Mode.TUN -> withTunDownstreams(cacheConfig, dynamicDownstreams)
            flowToken != null -> withFlowMetadata(cacheConfig, flowToken)
            else -> cacheConfig
        }
        // Avoid opening the listener in an idle or uncertain initial session.
        val gatewayConfig = if (gatewayTrial && verifiedGatewayDownstreams != null &&
            verifiedGatewayDownstreams.names.isNotEmpty() &&
            RootTetherDnsPolicy.enabled(true, true, true, true, false, baseConfig)) {
            runCatching {
                HevGatewayDnsConfig.prepare(
                    com.google.gson.JsonParser.parseString(baseConfig).asJsonObject,
                    HevGatewayDnsConfig.PORT, ipv6,
                    setOf(DataStore.mixedPort, DataStore.socksPort, DataStore.rootTproxyPort, DataStore.bpfBridgePort),
                    eligible = true
                )
            }.getOrNull()
        } else null
        val gatewayDnsPort = gatewayConfig?.let { HevGatewayDnsConfig.PORT }
        if (gatewayTrial) {
            if (gatewayDnsPort != null)
                Logs.i("ROOT HEV gateway DNS trial: port=$gatewayDnsPort downstreams=${verifiedGatewayDownstreams!!.names}")
            else Logs.w("ROOT HEV gateway DNS trial: no reliable active downstream or incompatible core config; using non-local DNS path")
        }
        val effectiveConfig = gatewayConfig?.let { gson.toJson(it) } ?: baseConfig
        val fullServiceCycle = RootServiceControlCyclePolicy.requiresFullCycle(
            mode != Mode.TUN, serviceControl.get("enabled")?.asBoolean == true, effectiveConfig)
        if (fullServiceCycle)
            Logs.i("ROOT Service Control: full native cycle for WireGuard/AWG; no retained core during Waiting")
        if (useFlow) Logs.i("ROOT flow metadata: enabled")
        val useMatcher = matcherAvailable(mode, ipv6)
        if (managed && mode == Mode.TUN) {
            val tun = managedTunInbound(com.google.gson.JsonParser.parseString(effectiveConfig).asJsonObject)
            if (tun != null) Logs.i("ROOT TUN effective config: include_interface=${tun.get("include_interface")} stack=${tun.get("stack")} mtu=${tun.get("mtu")} auto_route=${tun.get("auto_route")} auto_redirect=${tun.get("auto_redirect")}")
        }
        // A boot-started native daemon has no Android app monitor. Keep its native prefix
        // selectors for daemon-managed modes when start-on-boot is enabled.
        val daemonDownstreams = if (gatewayDnsPort != null) verifiedGatewayDownstreams!!.names
            else if (mode != Mode.TUN && bootEnabled) null else dynamicDownstreams?.names
        portConflict(mode)?.let { return it }
        // Use the same resolved executable for the installed config and its check.
        val stagedCorePath = RootBoot.exec(File(core.path)).absolutePath
        if (!RootRuntimeLayout.resetLogs()) return "Cannot prepare app-private ROOT logs"
        val stage = File(SagerNet.application.noBackupFilesDir, "root-stage").apply { mkdirs() }
        try {
            val cfg = File(stage, "config.json").apply { writeText(withLogFile(effectiveConfig)) }
            val dnsCaptureRequested = false // Ignore previously saved experimental settings.
            val tetherDnsHijack = gatewayDnsPort != null || RootTetherDnsPolicy.enabled(
                requested = dnsCaptureRequested,
                managed = managed && core.bundled,
                supportedMode = mode == Mode.TPROXY || mode == Mode.TUN2SOCKS,
                exactDownstreams = daemonDownstreams != null,
                startOnBoot = DataStore.configurationStore.getBoolean("startOnBoot", false),
                coreConfig = baseConfig
            )
            if (dnsCaptureRequested)
                Logs.i("ROOT ${mode.wire} tether DNS interception: ${if (gatewayDnsPort != null) "experimental gateway DNS" else if (!tetherDnsHijack) "not eligible" else if (mode == Mode.TUN2SOCKS) if (ipv6) "IPv4 and IPv6 non-local DNS only" else "IPv4 non-local unicast only" else "enabled"}")
            val dcfg = File(stage, "asteriskd.json").apply {
                writeText(buildConfig(mode, stagedCorePath, tproxyPort, ipv6, effectiveConfig, flowToken, useMatcher, daemonDownstreams,
                    dynamicDownstreams?.ipv6Prefixes.orEmpty().map { it.subnet }, serviceControl, tetherDnsHijack, gatewayDnsPort))
            }
            if (managed) {
                io.nekohasekai.sagernet.fmt.ManagedInboundPolicy.validateRootDelivery(
                    com.google.gson.JsonParser.parseString(cfg.readText()).asJsonObject,
                    com.google.gson.JsonParser.parseString(dcfg.readText()).asJsonObject, mode.wire)
            }
            mark("generate configs")
            val prep = RootShell.run(
                "set -e",
                "umask 077",
                // All modes use the same root-owned directory, including the gateway WAL.
                RootRuntimeLayout.rootDirectoryCommand(runDir),
                "test -d ${RootShell.q(logDir)} && test ! -L ${RootShell.q(logDir)} && test \"\$(stat -c %u ${RootShell.q(logDir)})\" = ${android.os.Process.myUid()}",
                "rm -f ${RootShell.q(runDir)}/geoip.db ${RootShell.q(runDir)}/geosite.db",
                "rm -f ${RootShell.q(runDir)}/nf-tether-request ${RootShell.q(runDir)}/nf-tether-request.new ${RootShell.q(runDir)}/nf-tether-ack ${RootShell.q(runDir)}/.nf-tether-ack.new",
                "cp -f ${RootShell.q(cfg)} ${RootShell.q("$configPath.new")} && chmod 600 ${RootShell.q("$configPath.new")} && mv -f ${RootShell.q("$configPath.new")} ${RootShell.q(configPath)} || exit 1",
                "cp -f ${RootShell.q(dcfg)} ${RootShell.q("$daemonConfigPath.new")} && chmod 600 ${RootShell.q("$daemonConfigPath.new")} && mv -f ${RootShell.q("$daemonConfigPath.new")} ${RootShell.q(daemonConfigPath)} || exit 1",
                "test -x ${RootShell.q(binary)}",
                when (mode) {
                    Mode.TUN2SOCKS -> "test -x ${RootShell.q(hevBinary)}"
                    Mode.BPF2SOCKS -> "test -x ${RootShell.q(bpfBinary)}"
                    else -> "true"
                },
                // Validate the installed JSON with the exact staged executable, before launching.
                // Keep both operations in one su transaction, preserving the failure reason.
                "${RootShell.q(stagedCorePath)} check -c ${RootShell.q(configPath)} || { echo 'sing-box check failed' >&2; exit 1; }",
                timeoutMs = 40_000,
            )
            if (!prep.ok) return prep.err.ifBlank { prep.out }.ifBlank { "cannot prepare or validate $runDir" }
        } finally {
            stage.deleteRecursively()
        }

        mark("install and validate configs")

        // Protect selected downstreams before the daemon starts. This filter is
        // independent of its routing and does not change Android IPv6 sysctls.
        if (dynamicDownstreams?.blockIpv6 == true && !RootTetherIpv6Guard.ensure(dynamicDownstreams.names)) {
            RootTetherIpv6Guard.clear()
            return "ROOT tether: cannot install IPv6 forwarding guard"
        }
        // Publication happened only after the previous control socket disappeared.
        val command = if (monitorOnly) "monitor" else "start"
        val environment = RootShutdownHandoff.launchEnvironment(serviceHandoff)
        val r = RootShell.run(
            "${environment}nohup ${RootShell.q(binary)} $command --config ${RootShell.q(daemonConfigPath)} </dev/null >${RootShell.q("$logDir/asteriskd.out")} 2>&1 &",
            timeoutMs = 10_000,
        )
        if (!r.ok) {
            shutdown()
            return r.err.ifBlank { "failed to launch asteriskd" }
        }

        mark("spawn daemon")
        // Keep log-forward SU processes out of the readiness critical path.
        // The tailer starts at byte zero, so startup logs are still collected.
        val waitStarted = SystemClock.elapsedRealtime()
        val deadline = waitStarted + 25_000
        var last = ""
        var firstPoll = true
        while (SystemClock.elapsedRealtime() < deadline) {
            // Fast first check; keep the normal cadence and failure grace period.
            Thread.sleep(if (firstPoll) 100L else if (SystemClock.elapsedRealtime() - waitStarted < 2000L) 200L else 500L)
            firstPoll = false
            val st = status()
            last = st
            val phase = PHASE.find(st)?.groupValues?.get(1)
            val statusResult = parseControlResult(st, "status")
            val nativeHealth = RootHealth.parse(statusResult, OWNER, expectedMode = mode.wire)
            val waiting = RootLifecyclePolicy.readyWaiting(monitorOnly || serviceHandoff != null,
                serviceControl.get("enabled")?.asBoolean == true, nativeHealth,
                RootHealth.snapshotPhase(statusResult),
                fullCycle = fullServiceCycle || mode == Mode.TUN)
            if (nativeHealth == RootHealth.RUNNING || waiting) {
                mark("wait for readiness")
                if (!waiting && mode == Mode.TUN && managed && dynamicDownstreams != null &&
                    !RootTunForwarding.ensure(dynamicDownstreams.names, dynamicDownstreams.ipv6Enabled)) {
                    shutdown()
                    return "ROOT TUN: cannot install Android hotspot forwarding exceptions"
                }
                if (dynamicDownstreams?.blockIpv6 == true && !RootTetherIpv6Guard.ensure(dynamicDownstreams.names)) {
                    shutdown()
                    return "ROOT tether: cannot verify IPv6 forwarding guard"
                }
                if (bootEnabled) {
                    // Keep boot files independent of the live JSON. A managed ROOT TUN
                    // boots with lo only until native downstream reconciliation is available.
                    val bootCore = if (managed && mode == Mode.TUN)
                        withTunDownstreams(cacheConfig, null) else effectiveConfig
                    val bootDaemon = com.google.gson.JsonParser.parseString(
                        buildConfig(mode, RootBoot.exec(File(core.path)).absolutePath, tproxyPort,
                            ipv6, bootCore, flowToken, useMatcher,
                            downstreams = if (gatewayDnsPort != null) emptyList() else null,
                            serviceControl = serviceControl, tetherDnsHijack = gatewayDnsPort != null,
                            gatewayDnsPort = gatewayDnsPort)
                    ).asJsonObject.apply {
                        addProperty("coreConfigPath", RootBoot.bootCoreConfigPath)
                    }
                    val bootPolicy = if (managed) buildString {
                        appendLine("mode ${mode.wire}")
                        appendLine("ipv6 ${if (ipv6) 1 else 0}")
                        appendLine("block6 ${if (!ipv6 && DataStore.rootDisableSystemIpv6) 1 else 0}")
                        val selectors = tetherSelectors() + if (DataStore.tetherWifi) listOf("swlan+", "wifi+") else emptyList()
                        (selectors + if (mode == Mode.TUN) configuredTunInterfaces() else emptyList())
                            .filter { interfaceSelector.matches(it) && it.removeSuffix("+") !in internalInterfaces }
                            .distinct().forEach { appendLine("select $it") }
                        ignoredInterfaces().forEach { appendLine("ignore $it") }
                    } else null
                    // Marker strings are inserted structurally and replaced only by
                    // validated kernel-derived values by the boot monitor.
                    val templateCore = if (managed && mode == Mode.TUN && core.bundled) {
                        val json = com.google.gson.JsonParser.parseString(withLogFile(bootCore)).asJsonObject
                        managedTunInbound(json)?.let { inbound ->
                            inbound.add("include_interface", strings(listOf("lo", "__NF_BOOT_IFACES__")))
                            val old = inbound.get("route_exclude_address")?.let {
                                if (it.isJsonArray) it.asJsonArray.map { item -> item.asString } else listOf(it.asString)
                            }.orEmpty()
                            inbound.add("route_exclude_address", strings(old + "__NF_BOOT_LOCAL__"))
                            gson.toJson(json)
                        }
                    } else null
                    val templateDaemon = if (templateCore != null || gatewayDnsPort != null) bootDaemon.deepCopy().apply {
                        addProperty("coreConfigPath", RootBoot.runtimeBootCorePath)
                        getAsJsonObject("network").add("hotspotInterfaces", strings(listOf("__NF_BOOT_IFACES__")))
                    } else null
                    val bootError = runCatching {
                        if (managed) {
                            io.nekohasekai.sagernet.fmt.ManagedInboundPolicy.validateRootDelivery(
                                com.google.gson.JsonParser.parseString(bootCore).asJsonObject,
                                bootDaemon, mode.wire)
                        }
                        RootBoot.publish(withLogFile(bootCore), gson.toJson(bootDaemon), bootPolicy,
                            templateCore, templateDaemon?.let { gson.toJson(it) }, bootInputRevision)
                    }
                        .getOrElse { it.message ?: "boot snapshot write failed" }
                    bootError?.let { Logs.w("ROOT boot: snapshot not published: $it") }
                    if (managed && mode == Mode.TUN)
                        Logs.i("ROOT boot: managed TUN starts phone-only; autonomous templates=${templateCore != null}")
                }
                hotTetherServiceControl = serviceControl.get("enabled")?.asBoolean == true
                hotTetherEnabled = managed && daemonDownstreams != null &&
                    mode in listOf(Mode.TPROXY, Mode.TUN2SOCKS, Mode.BPF2SOCKS) &&
                    (!hotTetherServiceControl || (!bootEnabled && gatewayDnsPort == null))
                appliedDownstreams = dynamicDownstreams
                startedWaiting = waiting
                startedSupervisorPid = RootHealth.snapshot(statusResult)?.get("supervisorPid")?.asInt ?: 0
                startLogForward(mode)
                if (!waiting && mode == Mode.TUN && managed) startTunDiagnostics(dynamicDownstreams ?: DownstreamSnapshot(emptyList(), emptyList()), ipv6)
                return null
            }
            if (nativeHealth == RootHealth.FAILED || nativeHealth == RootHealth.CYCLE_FAILED) break
            // The first fast poll can race daemon/control-socket initialization.
            // Give it the initial 2s window before interpreting stopped/no PID as failure.
            if (SystemClock.elapsedRealtime() - waitStarted >= 2000L &&
                (phase == "stopped" || !alive())) break
        }
        mark("readiness failed")
        val out = RootShell.run("tail -n 15 ${RootShell.q("$logDir/asteriskd.out")}; echo ---; tail -n 25 ${RootShell.q(logPath)}; echo ---; tail -n 15 ${RootShell.q("$logDir/error.log")}").out
        val safe = io.nekohasekai.sagernet.ktx.LogRedactor.text(
            "asteriskd: ${last.ifBlank { "did not become ready" }}\n$out"
        )
        Logs.w(safe)
        shutdown()
        return safe
    }

    /** the daemon, the core and the helpers must not fight over a port */
    private fun portConflict(mode: Mode): String? {
        val ports = mutableListOf("local proxy" to DataStore.mixedPort)
        when (mode) {
            Mode.TPROXY -> ports += "tproxy" to DataStore.rootTproxyPort
            Mode.TUN2SOCKS -> ports += "socks5" to DataStore.socksPort
            Mode.BPF2SOCKS -> { ports += "socks5" to DataStore.socksPort; ports += "bpf2socks" to DataStore.bpfBridgePort }
            else -> {}
        }
        for (i in ports.indices) for (j in i + 1 until ports.size) {
            if (ports[i].second == ports[j].second) return "Port ${ports[i].second} is used by both ${ports[i].first} and ${ports[j].first}: change it in Settings → Local proxy"
        }
        return null
    }

    private val controlBinary get() = File(libDir, "libasteriskd.so")
    fun status(): String = RootShell.run("${RootShell.q(controlBinary)} status 2>&1", timeoutMs = 5_000).out.trim()

    fun phase(): String? = runCatching {
        val result = control("status", 5000, telemetry = true) ?: return null
        if (result.get("code")?.asString != "ok") return null
        val snapshot = RootHealth.snapshot(result) ?: return null
        if (snapshot.get("owner")?.asString != OWNER ||
            (snapshot.get("supervisorPid")?.asInt ?: 0) <= 0) return null
        snapshot.get("phase")?.asString
    }.getOrNull()

    private fun alive(): Boolean =
        RootShell.run("pgrep -x libasteriskd.so >/dev/null", timeoutMs = 3_000).ok

    private fun control(command: String, timeout: Long, telemetry: Boolean = false): JsonObject? {
        // Startup, teardown, and tether transaction verification must not
        // queue behind diagnostic telemetry or a busy reusable shell.
        val response = if (telemetry && command == "status")
            RootShell.read("${RootShell.q(controlBinary)} status", timeoutMs = timeout)
        else RootShell.run("${RootShell.q(controlBinary)} $command", timeoutMs = timeout)
        return runCatching {
            if (response.code !in listOf(0, 3)) return null
            parseControlResult(response.out, command)
        }.getOrNull()
    }

    private fun parseControlResult(raw: String, command: String): JsonObject? = runCatching {
        val envelope = com.google.gson.JsonParser.parseString(raw).asJsonObject
        val version = envelope.get("protocolVersion") ?: return null
        if (!version.isJsonPrimitive || !version.asJsonPrimitive.isNumber ||
            version.asString.toIntOrNull() != 2 || envelope.get("requestId")?.asString != command) return null
        envelope.getAsJsonObject("result")
    }.getOrNull()

    /**
     * Wait for the native cleanup acknowledgement and disappearance of the control socket.
     * Do not kill an arbitrary asteriskd by process name: that skips cleanup and can strand
     * TC/BPF hooks or Android offload settings.
     */
    // State is telemetry, not an ownership token. Never use its child PIDs
    // to kill processes or infer that an arbitrary kernel object is ours.
    internal fun cleanupEvidence(file: String = statePath): RootCleanupEvidence {
        val path = RootShell.q(file)
        val result = RootShell.run(
            "if [ -L $path ]; then exit 1; elif [ -f $path ]; then cat $path; elif [ -e $path ]; then exit 1; else echo NF_STATE_ABSENT; fi",
            timeoutMs = 5000,
        )
        return RootCleanupEvidence.parse(result.ok, result.out, OWNER)
    }

    private fun clearAppTetherRules(): Boolean {
        // Both families/guards must be attempted even when one fails.
        val forwarding = RootTunForwarding.clear()
        val ipv6 = RootTetherIpv6Guard.clear()
        return forwarding && ipv6
    }

    /** Prepare private directories without reading or importing legacy files. */
    internal fun preparePrivateRuntime(): String? =
        if (RootRuntimeLayout.ensure()) null else "Cannot create private ROOT directory"

    @Synchronized
    private fun shutdownVerified(forStartup: Boolean = false, monitorAlreadyQuiesced: Boolean = false,
                                 bootOnly: Boolean = false, expectedSupervisorPid: Int? = null,
                                 expectedMode: String? = null,
                                 handoff: ((JsonObject) -> Unit)? = null): Boolean {
        if (!monitorAlreadyQuiesced && !RootBoot.quiesceMonitor()) return false
        hotTetherEnabled = false
        hotTetherServiceControl = false
        appliedDownstreams = null
        stopTunDiagnostics()
        stopLogForward()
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
        if (snapshot.get("owner")?.asString != OWNER || pid <= 0 ||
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
            if (ackPid != pid || ack.get("owner")?.asString != OWNER ||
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

    /** Read-only discovery of a live process independent of profile/snapshot freshness.
     * A recovery Stop still verifies the identity again in the service process. */
    internal fun ownedSupervisorPid(bootOnly: Boolean = false): Int? = runCatching {
        val status = control("status", 5000) ?: return null
        if (status.get("code")?.asString != "ok") return null
        val snapshot = RootHealth.snapshot(status) ?: return null
        val pid = snapshot.get("supervisorPid")?.asInt ?: return null
        if (pid <= 0 || snapshot.get("owner")?.asString != OWNER ||
            Mode.values().none { it.wire == snapshot.get("mode")?.asString }) return null
        val bootPaths = listOf(RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath)
        val paths = if (bootOnly) bootPaths else listOf(daemonConfigPath) + bootPaths
        val owned = RootShell.read(
            "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fx " +
                paths.joinToString(" ") { "-e " + RootShell.q(it) }, timeoutMs = 3000)
        pid.takeIf { owned.ok && owned.out.trim() in paths }
    }.getOrNull()

    /** A single bounded retry; never act on a replacement supervisor. */
    @Synchronized
    private fun shutdownWithRetry(bootOnly: Boolean = false,
                                  expectedPid: Int? = null,
                                  monitorAlreadyQuiesced: Boolean = false,
                                  expectedMode: String? = null,
                                  handoff: ((JsonObject) -> Unit)? = null): Boolean {
        if (!monitorAlreadyQuiesced && !RootBoot.quiesceMonitor()) return false
        val pid = expectedPid ?: ownedSupervisorPid(bootOnly)
        fun attempt(): Boolean = runCatching {
            shutdownVerified(monitorAlreadyQuiesced = true, bootOnly = bootOnly,
                expectedSupervisorPid = pid, expectedMode = expectedMode, handoff = handoff)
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

    /** User-confirmed recovery, with no dependency on selected profile or boot revision. */
    @Synchronized
    internal fun recoverStop(expectedPid: Int): Boolean {
        if (expectedPid <= 0 || !RootBoot.quiesceMonitor()) return false
        val status = control("status", 5000) ?: return false
        if (status.get("code")?.asString != "not_running" &&
            ownedSupervisorPid() != expectedPid) return false
        val cleaned = shutdownWithRetry(expectedPid = expectedPid, monitorAlreadyQuiesced = true)
        if (cleaned) RootBoot.purgeDisabledSnapshot()
        return cleaned
    }

    internal data class PendingBootStop(val cleaned: Boolean, val waiting: Boolean?, val token: String? = null)

    /**
     * An explicit Stop or Reload may arrive before RootProxyInstance has
     * adopted the autonomous supervisor. Fence service.d first. Unlike
     * adoption, cancellation must not depend on the selected profile or the
     * latest input revision: a legitimate edit may have invalidated both.
     * Never stop an interactive or foreign supervisor through this path.
     */
    @Synchronized
    internal fun stopPendingBoot(): PendingBootStop = runCatching {
        val failed = PendingBootStop(false, null)
        if (!RootBoot.quiesceMonitor()) return failed
        val before = control("status", 5000) ?: return failed
        if (before.get("code")?.asString == "not_running") {
            // No live policy to inherit. A queued Reload cannot turn absence
            // into authorization for an ordinary start.
            return PendingBootStop(shutdownVerified(monitorAlreadyQuiesced = true, bootOnly = true), null)
        }
        if (before.get("code")?.asString != "ok") return failed
        val snapshot = RootHealth.snapshot(before) ?: return failed
        val pid = snapshot.get("supervisorPid")?.asInt ?: return failed
        val mode = snapshot.get("mode")?.asString ?: return failed
        if (pid <= 0 || snapshot.get("owner")?.asString != OWNER ||
            Mode.values().none { it.wire == mode }) return failed
        val paths = listOf(RootBoot.bootConfigPath, RootBoot.runtimeBootConfigPath)
        val owned = RootShell.read(
            "tr '\\000' '\\n' </proc/$pid/cmdline | grep -Fx " +
                paths.joinToString(" ") { "-e " + RootShell.q(it) }, timeoutMs = 3000)
        val path = owned.out.trim()
        if (!owned.ok || path !in paths) return failed

        // Even if policy cannot be read, explicit Stop still shuts down the
        // proven boot owner. Restart requires a separately verified state.
        val policy = runCatching {
            val config = RootShell.read("cat ${RootShell.q(path)}", timeoutMs = 3000)
            if (!config.ok) return@runCatching null
            val doc = com.google.gson.JsonParser.parseString(config.out).asJsonObject
            if (doc.get("owner").asString != OWNER || doc.get("mode").asString != mode) null
            else doc.getAsJsonObject("serviceControl").get("enabled").asBoolean
        }.getOrNull()
        var waiting: Boolean? = null
        var token: String? = null
        // Unarmed boot sessions cannot race an automatic Service Control stop.
        if (policy == false)
            waiting = RootBootAdoptionPolicy.waiting(sessionHealth(pid, mode), false)
        val handoff: ((JsonObject) -> Unit)? = if (policy == true) { result ->
            RootShutdownHandoff.waiting(result, pid, mode)?.let {
                waiting = it
                token = RootShutdownHandoff.token(result, pid, mode)
            }
        } else null
        val cleaned = shutdownWithRetry(bootOnly = true, expectedPid = pid,
            monitorAlreadyQuiesced = true, expectedMode = mode, handoff = handoff)
        if (cleaned) RootBoot.purgeDisabledSnapshot()
        Logs.i("ROOT pending boot stop: cleaned=$cleaned waiting=$waiting")
        PendingBootStop(cleaned, if (cleaned) waiting else null, if (cleaned) token else null)
    }.getOrElse {
        Logs.w(it)
        PendingBootStop(false, null)
    }

    /** Restore does not take ownership of a detached or unknown supervisor.
     * Quiesce autonomous starts, then require both native absence and cleanup
     * evidence. A vanished socket or a failed su command is not proof. */
    @Synchronized
    internal fun confirmStoppedForRestore(): Boolean {
        if (!RootBoot.quiesceMonitor()) return false
        if (control("status", 5000)?.get("code")?.asString != "not_running") return false
        val noLauncher = RootShell.run(
            "command -v pgrep >/dev/null 2>&1 || exit 1",
            "if pgrep -x libasteriskd.so >/dev/null; then exit 1; else test \"\$?\" = 1; fi",
            timeoutMs = 5000
        ).ok
        return noLauncher && cleanupEvidence() in
            listOf(RootCleanupEvidence.NO_STATE, RootCleanupEvidence.STOPPED)
    }

    /** Ends the cycle and the supervisor; it removes its own rules/routes/devices first. */
    fun shutdown(): Boolean = finishShutdown()

    /** A session that already verified its native identity must never stop
     * a replacement supervisor, even when the observer has been cancelled. */
    internal fun shutdownOwned(pid: Int, mode: String): Boolean =
        pid > 0 && Mode.values().any { it.wire == mode } && finishShutdown(pid, mode)

    internal data class ReloadStop(val cleaned: Boolean, val waiting: Boolean?, val token: String? = null)

    internal fun shutdownForReload(pid: Int, mode: String): ReloadStop {
        if (pid <= 0 || Mode.values().none { it.wire == mode }) return ReloadStop(false, null)
        var waiting: Boolean? = null
        var token: String? = null
        val clean = finishShutdown(pid, mode) { result ->
            RootShutdownHandoff.waiting(result, pid, mode)?.let {
                waiting = it
                token = RootShutdownHandoff.token(result, pid, mode)
            }
        }
        return ReloadStop(clean, if (clean) waiting else null, if (clean) token else null)
    }

    private fun finishShutdown(expectedPid: Int? = null, expectedMode: String? = null,
                               handoff: ((JsonObject) -> Unit)? = null): Boolean {
        val clean = runCatching {
            shutdownWithRetry(expectedPid = expectedPid, expectedMode = expectedMode, handoff = handoff)
        }.getOrElse {
            Logs.w(it)
            false
        }
        if (!clean) {
            Logs.w("ROOT supervisor: cleanup not confirmed; no forced kill")
            // Log forwarding has already stopped. Preserve the native shutdown
            // diagnostics now, before a later start rotates/truncates logPath.
            val tail = RootShell.run(
                "tail -n 30 ${RootShell.q(logPath)}",
                timeoutMs = 3000
            )
            if (tail.ok && tail.out.isNotBlank())
                Logs.w("ROOT native shutdown diagnostics:\n${tail.out}")
        }
        if (clean) RootBoot.purgeDisabledSnapshot()
        return clean
    }
}
