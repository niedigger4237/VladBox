package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.root.RootCore
import io.nekohasekai.sagernet.bg.root.RootDaemon
import io.nekohasekai.sagernet.bg.root.RootShell
import io.nekohasekai.sagernet.bg.root.RootHealth
import io.nekohasekai.sagernet.bg.root.RootHealthConfirmation
import io.nekohasekai.sagernet.bg.root.ServiceControl
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull
import io.nekohasekai.sagernet.bg.root.RootWatch
import io.nekohasekai.sagernet.bg.root.RootTunNetworkMonitor
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.ktx.Logs

/**
 * Runs the profile in an external sing-box executed as root instead of the in-process core.
 * asteriskd (RootDaemon) starts the core and owns all routing/firewall state:
 *  - Key.MODE_ROOT_TUN:    tun inbound (auto_route + auto_redirect) created by sing-box, device asterisk0
 *  - Key.MODE_ROOT_TPROXY: tproxy inbound + asteriskd's iptables/policy-routing rules
 *  - Key.MODE_ROOT_TUN2SOCKS / MODE_ROOT_BPF2SOCKS: the mixed (SOCKS) inbound fed by hev-socks5-tunnel / bpf2socks
 */
class RootProxyInstance(profile: ProxyEntity, service: BaseService.Interface?) :
    ProxyInstance(profile, service) {

    @Volatile private var started = false
    internal fun isStartedForProbe(): Boolean = started
    internal var startWaitingOverride: Boolean? = null
    internal var waitingAtStart = false
        private set
    private var serviceControlArmed = false
    private var supervisorPid = 0
    private var supervisorMode = ""
    private var tunNetworkMonitor: RootTunNetworkMonitor? = null

    override suspend fun loadConfig() {
        // no in-process core: `box` stays uninitialised
    }

    override fun startCore() {
        val start = android.os.SystemClock.elapsedRealtime()
        var last = start
        fun mark(stage: String) {
            val now = android.os.SystemClock.elapsedRealtime()
            Logs.i("ROOT startup: $stage ${now - last} ms (total ${now - start} ms)")
            last = now
        }
        if (!RootShell.isAvailable()) throw IllegalStateException("Root access was denied")

        mark("su access")
        RootDaemon.preparePrivateRuntime()?.let { throw IllegalStateException(it) }
        val core = RootCore.resolve() ?: throw IllegalStateException("No sing-box core for root mode")
        mark("resolve core")
        val fingerprint = RootCore.fingerprint(core.path)
        Logs.i("root core: ${core.label} (${core.path}); source=${if (core.bundled) "bundled" else if (core.patched) "patched" else "external"}; sha256=$fingerprint")

        mark("core fingerprint")

        val mode = when (DataStore.serviceMode) {
            Key.MODE_ROOT_TPROXY -> RootDaemon.Mode.TPROXY
            Key.MODE_ROOT_TUN2SOCKS -> RootDaemon.Mode.TUN2SOCKS
            Key.MODE_ROOT_BPF2SOCKS -> RootDaemon.Mode.BPF2SOCKS
            else -> RootDaemon.Mode.TUN
        }
        val ipv6 = DataStore.ipv6Mode != io.nekohasekai.sagernet.IPv6Mode.DISABLE
        val managed = !profile.isRawCoreConfig()
        val policy = ServiceControl.toJson()
        val monitorOnly = startWaitingOverride ?: ServiceControl.monitorRequested()
        if (monitorOnly && !ServiceControl.hasStartRule(policy))
            throw IllegalStateException("Service Control requires at least one valid start condition")
        serviceControlArmed = policy.get("enabled").asBoolean
        // Only the native core and ROOT helpers are available to the autonomous boot
        // supervisor. App-side plugin processes are not recreated at system boot.
        val allowAutonomousBoot = config.externalIndex.none { it.chain.isNotEmpty() }
        val autonomousRestart = serviceControlArmed || monitorOnly ||
            (allowAutonomousBoot && DataStore.configurationStore.getBoolean("startOnBoot", false))
        val manageDnsCache = managed && profile.type != ProxyEntity.TYPE_CONFIG &&
            (DataStore.dnsRootCacheStorage == "persistent" || DataStore.dnsRootCacheGeneration.isNotEmpty())
        fun cacheScope(active: RootCore.Active, hash: String): String? {
            if (!manageDnsCache || !active.bundled || DataStore.dnsEngineMode != "modern" ||
                DataStore.dnsRootCacheStorage != "persistent" ||
                config.selectorGroupId >= 0 || config.externalIndex.any { it.chain.isNotEmpty() } ||
                !hash.matches(Regex("[0-9a-fA-F]{64}"))) return null
            return runCatching {
                io.nekohasekai.sagernet.fmt.PersistentDnsPolicy.scope(
                    config.config, profile.id, io.nekohasekai.sagernet.database.RouteProfiles.selectedId(),
                    "root:${mode.wire}:$hash:${DataStore.dnsRootCacheGeneration}",
                    autonomousRestart = autonomousRestart
                ).also { scope ->
                    if (scope == null && autonomousRestart)
                        Logs.i("ROOT autonomous DNS cache scope unavailable; keeping memory cache")
                }
            }.getOrNull()
        }
        fun runtimeConfig(active: RootCore.Active): String =
            prepareChainRuntime(bundled = active.bundled)
        var err = RootDaemon.start(mode, core, runtimeConfig(core), DataStore.rootTproxyPort, ipv6, managed, policy, monitorOnly,
            manageDnsCache = manageDnsCache, dnsCacheScope = cacheScope(core, fingerprint),
            allowAutonomousBoot = allowAutonomousBoot)
        if (err != null && !core.bundled && RootCore.bundled.exists()) {
            // an installed (unpatched / incompatible) core must not leave the user without root mode
            Logs.w("core ${core.label} failed: $err\nretrying with the bundled core")
            val fallback = RootCore.Active(RootCore.bundled.absolutePath, "bundled", true)
            err = RootDaemon.start(
                mode, fallback, runtimeConfig(fallback), DataStore.rootTproxyPort, ipv6, managed, policy, monitorOnly,
                manageDnsCache = manageDnsCache, dnsCacheScope = cacheScope(fallback, RootCore.fingerprint(fallback.path)),
                allowAutonomousBoot = allowAutonomousBoot
            )
        }
        if (err != null) throw IllegalStateException(err)
        waitingAtStart = RootDaemon.startedWaiting
        supervisorPid = RootDaemon.startedSupervisorPid
        supervisorMode = mode.wire
        started = true
        mark("daemon ready")
    }

    private var rootLooper: RootTrafficLooper? = null
    private var rootScope: kotlinx.coroutines.CoroutineScope? = null

    override fun launch() {
        super.launch()
        startMonitoring()
    }

    /** Called by RootService: the blocking su/readiness commands run on IO.
     * Cancellation joins the startup before the service attempts shutdown. */
    internal suspend fun launchRoot() {
        launchPlugins()
        withContext(Dispatchers.IO) { startCore() }
        startMonitoring()
    }

    private fun startMonitoring() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        rootScope = scope
        rootLooper = service?.let { RootTrafficLooper(it.data, scope) }
        if (!waitingAtStart) rootLooper?.start()
        if (started) scope.launch { monitorHealth() }
        val initial = RootDaemon.appliedDownstreams
        val activeMode = DataStore.serviceMode
        val mode = when (activeMode) {
            Key.MODE_ROOT_TUN -> RootDaemon.Mode.TUN
            Key.MODE_ROOT_TPROXY -> RootDaemon.Mode.TPROXY
            Key.MODE_ROOT_TUN2SOCKS -> RootDaemon.Mode.TUN2SOCKS
            Key.MODE_ROOT_BPF2SOCKS -> RootDaemon.Mode.BPF2SOCKS
            else -> null
        }
        // No downstream can appear when every selector is disabled.
        // Retain the monitor for manual TUN interfaces and IPv6 guard repair.
        val needsTetherMonitor = mode != null && initial != null &&
            (initial.names.isNotEmpty() || initial.blockIpv6 ||
                RootDaemon.tetherSelectors().isNotEmpty() ||
                (mode == RootDaemon.Mode.TUN && RootDaemon.configuredTunInterfaces().isNotEmpty()))
        if (started && initial != null && mode != null && needsTetherMonitor) {
            tunNetworkMonitor = RootTunNetworkMonitor(mode, initial) {
                val owner = service
                if (owner != null && owner.data.proxy === this && started &&
                    owner.data.state == BaseService.State.Connected &&
                    DataStore.serviceMode == activeMode) {
                    // Preserve the normal cleanup/startup ordering, including the external daemon.
                    owner.stopRunner(restart = true)
                    true
                } else false
            }.also { it.start() }
        }
    }

    private suspend fun monitorHealth() {
        val confirmation = RootHealthConfirmation()
        // Wait for BaseService to publish Connected/Waiting before processing
        // the first watch snapshot; startup owns the initial state transition.
        while (withContext(Dispatchers.Main) {
            service?.data?.let { it.proxy === this@RootProxyInstance &&
                it.state == BaseService.State.Connecting } == true
        }) delay(100)
        if (!serviceControlArmed || supervisorPid <= 0) {
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                delay(if (serviceControlArmed) 2000L else 10000L)
                if (observeHealth(RootDaemon.health(), confirmation)) return
            }
            return
        }

        var retryMs = 2_000L
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            var received = false
            val stopped = coroutineScope {
                val events = RootWatch.events(RootDaemon.binary, supervisorPid, supervisorMode).produceIn(this)
                try {
                    while (true) {
                        // A quiet stream is normal; only initial connection needs
                        // a short deadline. The native watch has a bounded lease.
                        val next = withTimeoutOrNull(if (received) 130_000L else 8_000L) {
                            events.receiveCatching().getOrNull()
                        } ?: break
                        received = true
                        if (observeHealth(next, confirmation)) return@coroutineScope true
                    }
                    false
                } finally {
                    events.cancel()
                }
            }
            if (stopped) return
            // Disconnect, unsupported watch, or a terminal event is NOT proof
            // of a failed supervisor. Independently confirm via existing status.
            if (observeHealth(RootDaemon.health(), confirmation)) return
            if (received) retryMs = 2_000L
            val until = android.os.SystemClock.elapsedRealtime() + retryMs
            do {
                delay(2_000L)
                if (observeHealth(RootDaemon.health(), confirmation)) return
            } while (android.os.SystemClock.elapsedRealtime() < until)
            if (!received) retryMs = (retryMs * 2).coerceAtMost(60_000L)
        }
    }

    private suspend fun observeHealth(state: RootHealth, confirmation: RootHealthConfirmation): Boolean {
            if (serviceControlArmed && state in listOf(RootHealth.RUNNING, RootHealth.INACTIVE)) {
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    val owner = service
                    if (owner != null && owner.data.proxy === this@RootProxyInstance && started) {
                        if (state == RootHealth.INACTIVE && owner.data.state == BaseService.State.Connected) {
                            rootLooper?.stop()
                            owner.data.changeState(BaseService.State.Waiting)
                            owner.data.notification?.postServiceControlWaiting(true)
                            Logs.i("Service Control: waiting for next start condition")
                        } else if (state == RootHealth.RUNNING && owner.data.state == BaseService.State.Waiting) {
                            owner.data.changeState(BaseService.State.Connected)
                            owner.data.notification?.postServiceControlWaiting(false)
                            rootLooper?.start()
                            // Native policy starts the core independently of Android's
                            // connectivity callbacks. Reconcile tethering immediately.
                            tunNetworkMonitor?.onServiceResumed()
                            Logs.i("Service Control: service resumed")
                        }
                    }
                }
            }
            if (!confirmation.observe(state)) return false
            // Never automatically resurrect a crashing core/helper, including
            // an experimental Flow Metadata session.
            val stopped = withContext(kotlinx.coroutines.Dispatchers.Main) {
                val owner = service
                if (owner != null && owner.data.proxy === this@RootProxyInstance &&
                    started && owner.data.state in listOf(BaseService.State.Connected, BaseService.State.Waiting)) {
                    Logs.w("ROOT supervisor health: confirmed terminal state $state")
                    owner.stopRunner(restart = false, msg = "ROOT supervisor stopped or failed")
                    true
                } else false
            }
            if (stopped) return true
            confirmation.reset()
        return false
    }

    fun urlTest(url: String, timeoutMs: Int): Int = RootClashApi.urlTest(url, timeoutMs)

    private fun stopMonitoring() {
        tunNetworkMonitor?.close()
        tunNetworkMonitor = null
        rootLooper?.stop()
        rootLooper = null
        rootScope?.coroutineContext?.get(kotlinx.coroutines.Job)?.cancel()
        rootScope = null
    }

    /** Stop the native session before closing the app-side plugin pool.
     * Never retry a failed native shutdown synchronously from close(). */
    internal suspend fun stopNative(): Boolean {
        stopMonitoring()
        if (!started) return true
        return withContext(Dispatchers.IO + NonCancellable) {
            try {
                RootDaemon.shutdown()
            } finally {
                started = false
            }
        }
    }

    override fun close() {
        stopMonitoring()
        // Fallback for callers outside RootService; the normal service paths
        // always await stopNative() before close().
        try {
            if (started) {
                try { RootDaemon.shutdown() } finally { started = false }
            }
        } finally {
            super.close()
        }
    }
}
