package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.root.RootUnderlayAdmission
import io.nekohasekai.sagernet.bg.root.RootCore
import io.nekohasekai.sagernet.bg.root.RootDaemon
import io.nekohasekai.sagernet.bg.root.RootShell
import io.nekohasekai.sagernet.bg.root.RootHealth
import io.nekohasekai.sagernet.bg.root.RootBootAdoptionPolicy
import io.nekohasekai.sagernet.bg.root.RootServiceObserver
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import io.nekohasekai.sagernet.bg.root.ServiceControl
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    @Volatile internal var startWaitingOverride: Boolean? = null
    @Volatile internal var serviceHandoff: String? = null
    @Volatile private var handoffLaunchAttempted = false
    internal var bootInputRevision: String? = null
    internal var waitingAtStart = false
        private set
    private var serviceControlArmed = false
    private var supervisorPid = 0
    private var supervisorMode = ""
    // Set only by a successful interactive native launch; never infer from settings.
    private var generalUnderlayEligible = false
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

        val requestedMode = config.managedServiceMode ?: DataStore.serviceMode
        check(DataStore.serviceMode == requestedMode) { "ROOT mode changed during startup; reconnect" }
        val mode = when (requestedMode) {
            Key.MODE_ROOT_TPROXY -> RootDaemon.Mode.TPROXY
            Key.MODE_ROOT_TUN2SOCKS -> RootDaemon.Mode.TUN2SOCKS
            Key.MODE_ROOT_BPF2SOCKS -> RootDaemon.Mode.BPF2SOCKS
            Key.MODE_ROOT_TUN -> RootDaemon.Mode.TUN
            else -> error("Selected mode is not ROOT")
        }
        val ipv6 = DataStore.ipv6Mode != io.nekohasekai.sagernet.IPv6Mode.DISABLE
        val managed = !profile.isRawCoreConfig()
        val policy = ServiceControl.toJson()
        val monitorOnly = startWaitingOverride ?: ServiceControl.monitorRequested()
        // Preserve the actual start intent if a Reload cancels startup later.
        Logs.i("ROOT startup policy: monitorOnly=$monitorOnly inheritedWaiting=$startWaitingOverride serviceControl=${policy.get("enabled").asBoolean}")
        startWaitingOverride = monitorOnly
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
            if (!manageDnsCache || !active.bundled  ||
                DataStore.dnsRootCacheStorage != "persistent" ||
                config.selectorGroupId >= 0 || config.externalIndex.any { it.chain.isNotEmpty() } ||
                !hash.matches(Regex("[0-9a-fA-F]{64}"))) return null
            return runCatching {
                val routeId = requireNotNull(config.routingProfileId)
                io.nekohasekai.sagernet.database.BackupAssets.withCacheEpoch { epoch ->
                    io.nekohasekai.sagernet.fmt.PersistentDnsPolicy.rootScope(
                        config.config, profile.id, routeId,
                        "root:${mode.wire}:$hash:${DataStore.dnsRootCacheGeneration}:srs:$epoch",
                        io.nekohasekai.sagernet.bg.VpnDnsCacheNetwork.capture(),
                        autonomousRestart = autonomousRestart
                    )
                }.also { scope ->
                    if (scope == null)
                        Logs.i("ROOT managed DNS cache scope unavailable; keeping memory cache")
                }
            }.getOrNull()
        }
        fun runtimeConfig(active: RootCore.Active): String =
            prepareChainRuntime(bundled = active.bundled)
        val inherited = serviceHandoff?.takeIf { serviceControlArmed }
        handoffLaunchAttempted = inherited != null
        serviceHandoff = null
        var launchedCore = core
        var launchedConfig = runtimeConfig(core)
        var err = RootDaemon.start(mode, core, launchedConfig, DataStore.rootTproxyPort, ipv6, managed, policy, monitorOnly,
            manageDnsCache = manageDnsCache, dnsCacheScope = cacheScope(core, fingerprint),
            allowAutonomousBoot = allowAutonomousBoot, bootInputRevision = bootInputRevision, serviceHandoff = inherited)
        // Do not replay a potentially consumed handoff on a fallback core.
        if (err != null && inherited == null && !core.bundled && RootCore.bundled.exists()) {
            // an installed (unpatched / incompatible) core must not leave the user without root mode
            Logs.w("core ${core.label} failed: $err\nretrying with the bundled core")
            val fallback = RootCore.Active(RootCore.bundled.absolutePath, "bundled", true)
            launchedCore = fallback
            launchedConfig = runtimeConfig(fallback)
            err = RootDaemon.start(
                mode, fallback, launchedConfig, DataStore.rootTproxyPort, ipv6, managed, policy, monitorOnly,
                manageDnsCache = manageDnsCache, dnsCacheScope = cacheScope(fallback, RootCore.fingerprint(fallback.path)),
                allowAutonomousBoot = allowAutonomousBoot, bootInputRevision = bootInputRevision
            )
        }
        if (err != null) throw IllegalStateException(err)
        generalUnderlayEligible = managed && launchedCore.bundled && allowAutonomousBoot && runCatching {
            RootUnderlayAdmission.generalRescan(
                config = launchedConfig,
                expectedSecret = ClashApiSecret.value
            )
        }.getOrDefault(false)
        waitingAtStart = RootDaemon.startedWaiting
        supervisorPid = RootDaemon.startedSupervisorPid
        supervisorMode = mode.wire
        started = true
        mark("daemon ready")
    }

    private var rootLooper: RootTrafficLooper? = null
    private var rootScope: kotlinx.coroutines.CoroutineScope? = null
    private val recoveryPowerAccess = Mutex()
    private var recoveryPowerSequence = 0L
    private var managedRecoveryEndpoint = false

    /** Called on Main, and serialized within the current observer scope. */
    internal fun onRecoveryPowerChanged(refill: Boolean) {
        val owner = service ?: return
        val scope = rootScope ?: return
        if (!managedRecoveryEndpoint || !started || owner.data.proxy !== this ||
            owner.data.destroyed || owner.data.state != BaseService.State.Connected ||
            owner.data.rootHealth != RootHealth.RUNNING) return
        val session = owner.data.selectorSessionId
        val sequence = android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(recoveryPowerSequence + 1L)
        recoveryPowerSequence = sequence
        val idle = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
            io.nekohasekai.sagernet.SagerNet.power.isDeviceIdleMode
        scope.launch {
            recoveryPowerAccess.withLock {
                val current = withContext(Dispatchers.Main.immediate) {
                    started && owner.data.proxy === this@RootProxyInstance && !owner.data.destroyed &&
                        owner.data.state == BaseService.State.Connected && owner.data.rootHealth == RootHealth.RUNNING &&
                        owner.data.selectorSessionId == session && recoveryPowerSequence == sequence
                }
                if (!current) return@withLock
                val pid = RootDaemon.recoveryCorePid(supervisorPid, supervisorMode) ?: return@withLock
                val stillCurrent = withContext(Dispatchers.Main.immediate) {
                    started && owner.data.proxy === this@RootProxyInstance && !owner.data.destroyed &&
                        owner.data.state == BaseService.State.Connected && owner.data.rootHealth == RootHealth.RUNNING &&
                        owner.data.selectorSessionId == session && recoveryPowerSequence == sequence
                }
                if (!stillCurrent) return@withLock
                val applied = runCatching { RootRecoveryPower.send(pid, sequence, idle, refill) }.getOrDefault(false)
                if (applied) Logs.d("ROOT recovery: power hint applied, idle=$idle refill=$refill")
            }
        }
    }
    private var observer: RootServiceObserver? = null

    override fun launch() {
        super.launch()
        startMonitoring()
    }

    /** Called by RootService: the blocking su/readiness commands run on IO.
     * Cancellation joins the startup before the service attempts shutdown. */
    internal suspend fun launchRoot() {
        launchPlugins()
        withContext(Dispatchers.IO) { startCore() }
        // BaseService publishes the initial Connected/Waiting state first.
    }

    /** Attach only; never start a new core as a side effect of discovery. */
    internal suspend fun adoptBoot(): Boolean = withContext(Dispatchers.IO) {
        if (config.externalIndex.any { it.chain.isNotEmpty() }) return@withContext false
        val live = RootDaemon.adoptBoot(profile.id, !profile.isRawCoreConfig())
            ?: return@withContext false
        // Do not expand observation for an adopted executable until its
        // actual capabilities are verified. Preserve existing WG behavior.
        generalUnderlayEligible = false
        supervisorPid = live.pid
        supervisorMode = live.mode.wire
        serviceControlArmed = live.serviceControl
        waitingAtStart = live.waiting
        startWaitingOverride = live.waiting
        started = true
        true
    }

    internal fun startMonitoring() {
        if (!started || rootScope != null) return
        val owner = service ?: return
        if (owner.data.proxy !== this || owner.data.destroyed ||
            owner.data.state !in listOf(BaseService.State.Connected, BaseService.State.Waiting)) return
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        rootScope = scope
        managedRecoveryEndpoint = !profile.isRawCoreConfig() && runCatching {
            val endpoints = org.json.JSONObject(config.config).optJSONArray("endpoints")
            endpoints != null && (0 until endpoints.length()).any {
                endpoints.optJSONObject(it)?.optString("type") == "wireguard"
            }
        }.getOrDefault(false)
        onRecoveryPowerChanged(refill = false)
        val underlay = RootUnderlayAdmission.Observation(
            wireGuardRecovery = managedRecoveryEndpoint,
            generalRescan = generalUnderlayEligible
        )
        if (underlay.enabled) {
            scope.launch {
                io.nekohasekai.sagernet.bg.root.RootUnderlayObserver.observe { change ->
                    val observer = io.nekohasekai.sagernet.bg.root.RootUnderlayObserver
                    Logs.i("ROOT underlay: " + observer.describe(change.previous) + " -> " +
                        observer.describe(change.current))
                    if (change.requestsRescan) {
                        // The observer owns one serial, cancellable sender. The
                        // core only schedules its existing native monitor.
                        val session = withContext(Dispatchers.Main.immediate) {
                            if (rootScope === scope && started && owner.data.proxy === this@RootProxyInstance &&
                                !owner.data.destroyed && owner.data.state == BaseService.State.Connected &&
                                owner.data.rootHealth == RootHealth.RUNNING) owner.data.selectorSessionId else null
                        }
                        if (session != null) {
                            val pid = RootDaemon.recoveryCorePid(supervisorPid, supervisorMode)
                            val current = withContext(Dispatchers.Main.immediate) {
                                rootScope === scope && started && owner.data.proxy === this@RootProxyInstance &&
                                    !owner.data.destroyed && owner.data.state == BaseService.State.Connected &&
                                    owner.data.rootHealth == RootHealth.RUNNING && owner.data.selectorSessionId == session
                            }
                            if (pid != null && current) {
                                val sequence = android.os.SystemClock.elapsedRealtimeNanos()
                                val applied = runCatching { RootRecoveryPower.sendUnderlay(pid, sequence, underlay.sameInterfaceHint(change)) }.getOrDefault(false)
                                if (applied) Logs.i("ROOT underlay: native rescan hint accepted")
                            }
                        }
                    }
                }
            }
        }
        rootLooper = RootTrafficLooper(owner.data, scope)
        if (owner.data.state == BaseService.State.Connected) rootLooper?.start()
        observer = RootServiceObserver(
            RootDaemon.binary, supervisorPid, supervisorMode, serviceControlArmed,
            initialHealth = owner.data.rootHealth,
            onHealth = ::applyObservedHealth,
            onTerminal = ::onObservedTerminal
        ).also { it.start(scope) }
        val initial = RootDaemon.appliedDownstreams
        // Observe the native session that actually started or was adopted,
        // not a later settings selection.
        val mode = RootDaemon.Mode.values().firstOrNull { it.wire == supervisorMode }
        val activeMode = when (mode) {
            RootDaemon.Mode.TUN -> Key.MODE_ROOT_TUN
            RootDaemon.Mode.TPROXY -> Key.MODE_ROOT_TPROXY
            RootDaemon.Mode.TUN2SOCKS -> Key.MODE_ROOT_TUN2SOCKS
            RootDaemon.Mode.BPF2SOCKS -> Key.MODE_ROOT_BPF2SOCKS
            null -> null
        }
        // No downstream can appear when every selector is disabled.
        // Retain the monitor for manual TUN interfaces and IPv6 guard repair.
        val needsTetherMonitor = mode != null && initial != null &&
            (initial.names.isNotEmpty() || initial.blockIpv6 ||
                RootDaemon.tetherSelectors().isNotEmpty() ||
                (mode == RootDaemon.Mode.TUN && RootDaemon.configuredTunInterfaces().isNotEmpty()))
        if (started && initial != null && mode != null && needsTetherMonitor) {
            tunNetworkMonitor = RootTunNetworkMonitor(mode, initial, supervisorPid, owner.data.rootHealth) {
                val owner = service
                if (owner != null && owner.data.proxy === this && started &&
                    owner.data.state == BaseService.State.Connected &&
                    owner.data.rootHealth == RootHealth.RUNNING &&
                    DataStore.serviceMode == activeMode) {
                    // Preserve the normal cleanup/startup ordering, including the external daemon.
                    owner.stopRunner(restart = true)
                    true
                } else false
            }.also { it.start() }
        }
    }

    internal fun onScreenInteractiveChanged(interactive: Boolean) {
        val owner = service ?: return
        if (started && owner.data.proxy === this && !owner.data.destroyed)
            rootLooper?.reconcileScreen(interactive)
    }

    // Callbacks are serialized on Main by the session observer. No native
    // start/stop is performed by the observer itself.
    private suspend fun applyObservedHealth(state: RootHealth) {
        val owner = service ?: return
        if (owner.data.proxy !== this || !started || owner.data.destroyed ||
            owner.data.state !in listOf(BaseService.State.Connected, BaseService.State.Waiting)) return
        val before = owner.data.state
        val previousHealth = owner.data.rootHealth
        owner.data.rootHealth = state
        // Stop downstream confirmations before publishing Waiting. Resume
        // reconciliation only after the observer reports verified RUNNING.
        tunNetworkMonitor?.onServiceHealth(state)
        if (!serviceControlArmed) {
            if (state == RootHealth.RUNNING && previousHealth != RootHealth.RUNNING)
                onRecoveryPowerChanged(refill = false)
            owner.data.binder.serviceControlChanged()
            return
        }
        if (state == RootHealth.CYCLE_FAILED && previousHealth != state) {
            Logs.w("ROOT service cycle failed; native Service Control remains armed")
        }
        if ((state == RootHealth.INACTIVE || state == RootHealth.CYCLE_FAILED) &&
            owner.data.state == BaseService.State.Connected) {
            rootLooper?.stop()
            owner.data.changeState(BaseService.State.Waiting)
            owner.data.notification?.postServiceControlWaiting(true)
            if (state == RootHealth.INACTIVE) Logs.i("Service Control: waiting for next start condition")
        } else if (state == RootHealth.RUNNING && owner.data.state == BaseService.State.Waiting) {
            owner.data.changeState(BaseService.State.Connected)
            owner.data.notification?.postServiceControlWaiting(false)
            // Notification updates can suspend while manual Stop/Reload wins.
            if (owner.data.proxy !== this || owner.data.destroyed ||
                owner.data.state != BaseService.State.Connected || !started) return
            rootLooper?.start()
            onRecoveryPowerChanged(refill = false)
            Logs.i("Service Control: service resumed")
        }
        // changeState already publishes an atomic snapshot for transitions.
        if (owner.data.proxy === this && owner.data.state == before && !owner.data.destroyed)
            owner.data.binder.serviceControlChanged()
    }

    private fun onObservedTerminal(state: RootHealth): Boolean {
        val owner = service ?: return false
        if (owner.data.proxy !== this || !started || owner.data.destroyed ||
            owner.data.state !in listOf(BaseService.State.Connected, BaseService.State.Waiting)) return false
        Logs.w("ROOT supervisor health: confirmed terminal state $state")
        owner.stopRunner(restart = false, msg = "ROOT supervisor stopped or failed")
        return true
    }

    fun urlTest(url: String, timeoutMs: Int): Int = RootClashApi.urlTest(url, timeoutMs)

    private fun stopMonitoring(): Job? {
        val sessionJob = rootScope?.coroutineContext?.get(Job)
        observer?.stop()
        observer = null
        tunNetworkMonitor?.close()
        tunNetworkMonitor = null
        rootLooper?.stop()
        rootLooper = null
        sessionJob?.cancel()
        rootScope = null
        return sessionJob
    }

    /** Stop the native session before closing the app-side plugin pool.
     * Never retry a failed native shutdown synchronously from close(). */
    internal suspend fun stopNative(): Boolean {
        val owner = service
        val sessionJob = stopMonitoring()
        if (!started) {
            // Discovery failure alone is read-only. Only an explicit user
            // Stop or requested reload can cancel an unadopted boot cycle.
            if (owner == null) return true
            if (!owner.data.cancelPendingBoot) {
                if (owner.data.proxy === this && owner.data.restartAfterStop && !owner.data.destroyed) {
                    // A rapid selection before native launch may carry the same
                    // one-shot token. A launch already attempted must not replay it.
                    if (handoffLaunchAttempted) {
                        owner.data.restartAfterStop = false
                        owner.data.nextRootStartWaiting = null
                        owner.data.nextRootPolicyHandoff = null
                    } else owner.data.nextRootPolicyHandoff = serviceHandoff
                }
                return true
            }
            val result = withContext(Dispatchers.IO + NonCancellable) {
                RootDaemon.stopPendingBoot()
            }
            if (owner.data.proxy === this && owner.data.restartAfterStop && !owner.data.destroyed) {
                val waiting = RootBootAdoptionPolicy.restartWaiting(
                    owner.data.restartAfterStop, result.cleaned, result.waiting)
                if (waiting == null) {
                    owner.data.restartAfterStop = false
                    owner.data.nextRootStartWaiting = null
                    owner.data.nextRootPolicyHandoff = null
                    Logs.w("ROOT pending adoption reload cancelled: native state not verified")
                } else {
                    owner.data.nextRootStartWaiting = waiting
                    owner.data.nextRootPolicyHandoff = result.token
                    Logs.i("ROOT pending adoption reload: verified native waiting=$waiting")
                }
            }
            return result.cleaned
        }
        // Capture on Main; a later manual Stop can still veto this restart.
        val verifyPolicy = serviceControlArmed && owner?.data?.restartAfterStop == true
        var verifiedWaiting: Boolean? = null
        var verifiedToken: String? = null
        val cleaned = withContext(Dispatchers.IO + NonCancellable) {
            try {
                // Join all session-owned coroutines, including traffic, rather
                // than only the observer. Native cleanup must still run.
                val joined = sessionJob == null ||
                    withTimeoutOrNull(6000L) { sessionJob.join(); true } == true
                if (!joined) Logs.w("ROOT session observers did not close within their join budget")
                val stopped = if (verifyPolicy && joined) {
                    val result = RootDaemon.shutdownForReload(supervisorPid, supervisorMode)
                    verifiedWaiting = result.waiting
                    verifiedToken = result.token
                    result.cleaned
                } else RootDaemon.shutdownOwned(supervisorPid, supervisorMode)
                stopped && joined
            } finally {
                started = false
            }
        }
        // Never let a stale Connected UI snapshot undo a native policy pause.
        // Uncertain/terminal native state is not authorization to start again.
        if (verifyPolicy && owner != null && owner.data.proxy === this &&
            owner.data.restartAfterStop && !owner.data.destroyed) {
            val waiting = verifiedWaiting
            if (waiting == null) {
                owner.data.restartAfterStop = false
                owner.data.nextRootStartWaiting = null
                owner.data.nextRootPolicyHandoff = null
                Logs.w("ROOT reload cancelled: native Service Control state not verified")
            } else {
                owner.data.nextRootStartWaiting = waiting
                owner.data.nextRootPolicyHandoff = verifiedToken
                Logs.i("ROOT reload: verified native waiting=$waiting")
            }
        }
        return cleaned
    }

    override fun close() {
        stopMonitoring()
        // Fallback for callers outside RootService; the normal service paths
        // always await stopNative() before close().
        try {
            if (started) {
                try { RootDaemon.shutdownOwned(supervisorPid, supervisorMode) } finally { started = false }
            }
        } finally {
            super.close()
        }
    }
}
