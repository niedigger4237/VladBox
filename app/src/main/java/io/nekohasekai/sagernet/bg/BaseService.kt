package io.nekohasekai.sagernet.bg

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Network
import android.net.NetworkCapabilities
import android.os.*
import android.widget.Toast
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.BootReceiver
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.bg.proto.isRawCoreConfig
import io.nekohasekai.sagernet.bg.root.RootHealth
import io.nekohasekai.sagernet.bg.root.RootLifecyclePolicy
import io.nekohasekai.sagernet.bg.root.ServiceControl
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager
import io.nekohasekai.sagernet.utils.DefaultNetworkListener
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libcore.Libcore
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.utils.Util
import java.net.UnknownHostException

class BaseService {

    enum class State(
        val canStop: Boolean = false,
        val started: Boolean = false,
        val connected: Boolean = false,
    ) {
        /**
         * Idle state is only used by UI and will never be returned by BaseService.
         */
        Idle, Connecting(true, true, false), Connected(true, true, true), Stopping, Stopped,
        // Append: existing AIDL state ordinals stay stable.
        Waiting(true, true, false),
    }

    interface ExpectedException

    class Data internal constructor(private val service: Interface) {
        var state = State.Stopped
        internal var rootHealth = RootHealth.UNKNOWN
        var proxy: ProxyInstance? = null
        var notification: ServiceNotification? = null

        val receiver = broadcastReceiver { ctx, intent ->
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> service.persistStats()
                Action.CLOSE -> {
                    // User Stop must also fence a boot session not yet adopted.
                    if (adoptionInProgress) cancelPendingBoot = true
                    service.stopRunner()
                }
                Action.RELOAD -> service.reload()
                Action.ROUTING_CHANGED -> {
                    if (!destroyed && state.canStop) service.reload(routingChanged = true)
                }
                Action.SELECT_PROFILE -> applyProfileSelection()
                Action.SELECTOR_CHANGED -> selectorConfigurationChanged(
                    intent.getLongArrayExtra("groups") ?: longArrayOf(),
                    intent.getLongArrayExtra("profiles") ?: longArrayOf(),
                    intent.getBooleanExtra("subscriptionRefresh", false)
                )
                // Action.SWITCH_WAKE_LOCK -> runOnDefaultDispatcher { service.switchWakeLock() }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val idle = SagerNet.power.isDeviceIdleMode
                        val owner = proxy
                        val transitioned = lastDeviceIdle != idle
                        lastDeviceIdle = idle
                        if (transitioned && owner is io.nekohasekai.sagernet.bg.proto.RootProxyInstance) {
                            owner.onRecoveryPowerChanged(refill = !idle)
                        }
                        if (idle) {
                            if (owner?.isInitialized() == true) owner.box.sleep()
                        } else {
                            if (owner?.isInitialized() == true) owner.box.wake()
                            if (DataStore.wakeResetConnections) {
                                io.nekohasekai.sagernet.bg.core.resetCoreConnections()
                            }
                            // A real Doze exit refills only the current embedded
                            // WireGuard recovery episode. Do not gate on screen state.
                            if (transitioned && service is VpnService && owner?.isBoxInitialized() == true) {
                                val embedded = owner.box as? io.nekohasekai.sagernet.bg.core.LibcoreBox
                                if (embedded != null) binder.launch {
                                    if (proxy !== owner || destroyed || state != State.Connected ||
                                        SagerNet.power.isDeviceIdleMode) return@launch
                                    try {
                                        withContext(Dispatchers.IO) { embedded.notifyUnderlayRestored() }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Logs.w("VPN recovery: Doze exit notification failed", e)
                                    }
                                }
                            }
                        }
                    }
                }

                Action.RESET_UPSTREAM_CONNECTIONS -> runOnDefaultDispatcher {
                    io.nekohasekai.sagernet.bg.core.resetCoreConnections()
                    runOnMainDispatcher {
                        Util.collapseStatusBar(ctx)
                        Toast.makeText(ctx, "Reset upstream connections done", Toast.LENGTH_SHORT)
                            .show()
                    }
                }

                else -> service.stopRunner()
            }
        }
        private var lastDeviceIdle = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && SagerNet.power.isDeviceIdleMode
        var closeReceiverRegistered = false

        val binder = Binder(this)
        var connectingJob: Job? = null
        internal var stoppingJob: Job? = null
        internal var destroyed = false
        var networkListenerKey: Any? = null
        var networkReconnectJob: Job? = null
        @Volatile var restartAfterStop = false
        var nextRootStartWaiting: Boolean? = null
        internal var nextRootPolicyHandoff: String? = null
        internal var adoptionInProgress = false
        internal var cancelPendingBoot = false
        @Volatile var selectorSessionId: Long = 0L
        internal val trafficHistory = io.nekohasekai.sagernet.bg.proto.SessionTrafficBuffer()

        private fun applyProfileSelection() {
            if (destroyed || !state.canStop) return
            val owner = proxy ?: return
            val selected = DataStore.selectedProxy
            // Queued broadcasts read the latest selection. Duplicate selections
            // must not turn a successful hot switch into a full restart.
            if (selected > 0 && ((state == State.Connecting && owner.profile.id == selected) ||
                    (state != State.Connecting && DataStore.currentProfile == selected))) return
            service.reload()
        }

        private fun selectorConfigurationChanged(groups: LongArray, profiles: LongArray, subscriptionRefresh: Boolean) {
            if (destroyed || !state.canStop) return
            val owner = proxy ?: return
            // Managed ordinary chains and pinned route outbounds also depend on
            // immutable profile snapshots. Config may not be ready during startup.
            val config = runCatching { owner.config }.getOrNull()
            val policy = io.nekohasekai.sagernet.fmt.SelectorRoutingPolicy
            val changedGroups = groups.toSet()
            val changedProfiles = profiles.toSet()
            val affected = if (subscriptionRefresh) policy.subscriptionAffected(
                config != null, owner.profile.id, config?.selectorGroupId ?: -1L,
                config?.selectorDependencyIds.orEmpty(), config?.selectorProfileTags?.keys.orEmpty(),
                changedGroups, changedProfiles
            ) else policy.configurationAffected(
                owner.profile.id, owner.profile.groupId,
                config?.selectorGroupId ?: -1L,
                config?.selectorDependencyIds.orEmpty(),
                config?.selectorDependencyGroups.orEmpty(),
                config?.selectorProfileTags?.keys.orEmpty(),
                changedGroups, changedProfiles
            )
            if (!affected) return
            val selected = DataStore.selectedProxy
            if (selected <= 0 || SagerDatabase.proxyDao.getById(selected) == null) {
                if (DataStore.selectedProxy == selected) DataStore.selectedProxy = 0L
                service.stopRunner(false, (service as Context).getString(R.string.profile_empty))
                return
            }
            // The running outbound list and nested chains are immutable. Bypass
            // hot selection and rebuild through the existing service lifecycle.
            Logs.i("Managed configuration changed; rebuilding session")
            if (state == State.Waiting && !io.nekohasekai.sagernet.bg.root.ServiceControl.hasStartRule(
                    io.nekohasekai.sagernet.bg.root.ServiceControl.toJson())) {
                service.stopRunner(false)
            } else service.stopRunner(true)
        }

        fun getDashboardProfiles(sessionId: Long): String {
            if (state != State.Connected || destroyed || sessionId == 0L ||
                selectorSessionId != sessionId) return ""
            val owner = proxy ?: return ""
            val ready = if (owner is io.nekohasekai.sagernet.bg.proto.RootProxyInstance)
                owner.isStartedForProbe() else owner.isInitialized()
            if (!ready) return ""
            val config = owner.config
            val profiles = org.json.JSONObject()
            val tags = if (owner.profile.isRawCoreConfig()) emptyMap()
                else if (config.selectorGroupId >= 0) config.selectorProfileTags
                else config.profileTagMap + (owner.profile.id to io.nekohasekai.sagernet.fmt.TAG_PROXY)
            // Cap the response well below the Binder transaction limit.
            for ((id, tag) in tags.entries.take(1500)) {
                val member = config.trafficMap[tag]?.firstOrNull { it.id == id }
                    ?: owner.profile.takeIf { it.id == id } ?: continue
                profiles.put(tag, org.json.JSONObject()
                    .put("name", member.displayName().take(200))
                    .put("protocol", member.displayType().take(100)))
            }
            val snapshot = org.json.JSONObject().put("managedSelector", config.selectorGroupId >= 0)
                .put("profiles", profiles).toString()
            return snapshot.takeIf { it.toByteArray(Charsets.UTF_8).size <= 160_000 }
                ?: org.json.JSONObject().put("managedSelector", config.selectorGroupId >= 0).toString()
        }

        fun getActiveChainProfileId(sessionId: Long): Long {
            if (state != State.Connected || destroyed || sessionId == 0L ||
                selectorSessionId != sessionId) return 0L
            val owner = proxy ?: return 0L
            val ready = if (owner is io.nekohasekai.sagernet.bg.proto.RootProxyInstance)
                owner.isStartedForProbe() else owner.isInitialized()
            if (!ready || owner.chainStatisticsPlan == null) return 0L
            val id = DataStore.currentProfile
            return id.takeIf { it > 0 && owner.config.chainTrafficMappings.containsKey(it) } ?: 0L
        }

        fun getChainStatisticsPlan(sessionId: Long, profileId: Long): String {
            // Only the currently selected managed chain may be sampled. This
            // also invalidates an in-flight read during a selector hot switch.
            if (profileId <= 0L || getActiveChainProfileId(sessionId) != profileId) return ""
            val owner = proxy ?: return ""
            val plan = owner.chainStatisticsPlan ?: return ""
            val chain = owner.config.chainTrafficMappings[profileId] ?: return ""
            return io.nekohasekai.sagernet.bg.proto.ChainStatisticsSnapshotPolicy.encodePlan(chain, plan)
        }

        fun getSelectorProbeTag(sessionId: Long, profileId: Long): String {
            if (state != State.Connected || destroyed || sessionId == 0L ||
                selectorSessionId != sessionId) return ""
            val owner = proxy ?: return ""
            // ROOT owns an external daemon and intentionally has no LibCore box.
            val ready = if (owner is io.nekohasekai.sagernet.bg.proto.RootProxyInstance)
                owner.isStartedForProbe() else owner.isInitialized()
            if (!ready) return ""
            val config = owner.config
            val groupId = config.selectorGroupId
            if (groupId < 0) return ""
            val tag = config.selectorProfileTags[profileId] ?: return ""
            val profile = SagerDatabase.proxyDao.getById(profileId) ?: return ""
            val group = SagerDatabase.groupDao.getById(groupId) ?: return ""
            val running = config.trafficMap[tag].orEmpty()
            val saved = running.singleOrNull { it.id == profileId }
            val bean = profile.requireBean()
            if (!io.nekohasekai.sagernet.bg.proto.SelectorProbePolicy.eligible(
                    group.isSelector && profile.groupId == groupId,
                    group.frontProxy > 0 || group.landingProxy > 0,
                    running.map { it.id }.toSet() == setOf(profileId),
                    profile.type == ProxyEntity.TYPE_CHAIN || profile.type == ProxyEntity.TYPE_CONFIG ||
                        profile.needExternal(),
                    !bean.customConfigJson.isNullOrBlank() || !bean.customOutboundJson.isNullOrBlank() ||
                        !owner.profile.requireBean().customConfigJson.isNullOrBlank() ||
                        DataStore.globalCustomConfig.isNotBlank(),
                    saved != null && saved.type == profile.type && saved.requireBean() == bean &&
                        saved.displayName() == profile.displayName(),
                    config.selectorProfileTags.values.count { it == tag } == 1
                )) return ""
            return tag
        }

        fun selectManagedOutbound(sessionId: Long, group: String, tag: String): Int {
            if (state != State.Connected || destroyed || sessionId == 0L ||
                sessionId != selectorSessionId) return -1
            val owner = proxy ?: return -1
            val config = owner.config
            // Only the application-generated top-level selector owns a profile ID.
            if (config.selectorGroupId < 0 || group != io.nekohasekai.sagernet.fmt.TAG_PROXY) return 0
            val id = config.selectorProfileTags.entries.singleOrNull { it.value == tag }?.key ?: return -1
            val profile = SagerDatabase.proxyDao.getById(id) ?: return -1
            if (profile.groupId != config.selectorGroupId ||
                SagerDatabase.groupDao.getById(profile.groupId)?.isSelector != true) return -1
            DataStore.selectedProxy = id
            if (DataStore.currentProfile == id) {
                binder.selectorUpdated(id)
                return 1
            }
            // Reuse the service's validation and restart fallback, including external ROOT cores.
            service.reload()
            return if (state == State.Connected && DataStore.currentProfile == id) 1
            else if (state == State.Stopping || state == State.Connecting || restartAfterStop) 2
            else -1
        }

        fun changeState(s: State, msg: String? = null) {
            if (state == s && msg == null) return
            // Service Control may stop and recreate the external core without
            // replacing the Android service. Invalidate all old probe handles.
            if (s == State.Waiting) selectorSessionId = 0L
            if (s == State.Connected && selectorSessionId == 0L)
                selectorSessionId = android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
            trafficHistory.setSession(if (s.connected) selectorSessionId else 0L)
            if (s == State.Connecting || s == State.Stopped || s == State.Idle) rootHealth = RootHealth.UNKNOWN
            state = s
            DataStore.serviceState = s
            binder.stateChanged(s, msg)
        }
    }

    class Binder(private var data: Data? = null) : ISagerNetService.Stub(), CoroutineScope,
        AutoCloseable {
        private val callbacks = object : RemoteCallbackList<ISagerNetServiceCallback>() {
            override fun onCallbackDied(callback: ISagerNetServiceCallback?, cookie: Any?) {
                if (callback != null) callbackIdMap.remove(callback)
                super.onCallbackDied(callback, cookie)
            }
        }

        val callbackIdMap: MutableMap<ISagerNetServiceCallback, Int> = java.util.concurrent.ConcurrentHashMap()

        override val coroutineContext = Dispatchers.Main.immediate + Job()

        override fun getState(): Int = (data?.state ?: State.Idle).ordinal
        override fun getProfileName(): String = data?.proxy?.displayProfileName ?: "Idle"

        override fun registerCallback(cb: ISagerNetServiceCallback, id: Int) {
            if (id == SagerConnection.CONNECTION_ID_RESTART_BG) {
                Runtime.getRuntime().exit(0)
                return
            }
            if (!callbackIdMap.containsKey(cb)) {
                callbacks.register(cb)
            }
            callbackIdMap[cb] = id
        }

        private val broadcastMutex = Mutex()

        suspend fun broadcast(work: (ISagerNetServiceCallback) -> Unit) {
            broadcastMutex.withLock {
                val count = callbacks.beginBroadcast()
                try {
                    repeat(count) {
                        try {
                            work(callbacks.getBroadcastItem(it))
                        } catch (_: RemoteException) {
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    callbacks.finishBroadcast()
                }
            }
        }

        override fun unregisterCallback(cb: ISagerNetServiceCallback) {
            callbackIdMap.remove(cb)
            callbacks.unregister(cb)
        }

        override fun getSelectorSessionId(): Long =
            runBlocking(Dispatchers.Main.immediate) {
                data?.takeIf { it.state == State.Connected && !it.destroyed }?.selectorSessionId ?: 0L
            }

        override fun getDashboardSessionState(): LongArray =
            runBlocking(Dispatchers.Main.immediate) {
                val owner = data
                val state = owner?.state ?: State.Idle
                val id = owner?.takeIf { state.connected && !it.destroyed }?.selectorSessionId ?: 0L
                longArrayOf(state.ordinal.toLong(), id, android.os.SystemClock.elapsedRealtimeNanos())
            }

        private fun serviceControlSnapshot(): LongArray {
            val owner = data?.takeUnless { it.destroyed }
            return longArrayOf(
                (owner?.state ?: State.Idle).ordinal.toLong(),
                (owner?.rootHealth ?: RootHealth.UNKNOWN).ordinal.toLong(),
                android.os.SystemClock.elapsedRealtimeNanos()
            )
        }

        override fun getServiceControlSnapshot(): LongArray =
            runBlocking(Dispatchers.Main.immediate) { serviceControlSnapshot() }

        // Called on service Main; capture state and watermark before dispatch.
        fun serviceControlChanged() {
            val id = SagerConnection.CONNECTION_ID_SERVICE_CONTROL
            if (!callbackIdMap.containsValue(id)) return
            val snapshot = serviceControlSnapshot()
            launch {
                broadcast { if (callbackIdMap[it] == id) it.serviceControlChanged(snapshot) }
            }
        }

        override fun getDashboardTrafficHistory(sessionId: Long): LongArray =
            runBlocking(Dispatchers.Main.immediate) {
                val current = data?.takeIf { it.state == State.Connected && !it.destroyed &&
                    it.selectorSessionId == sessionId && sessionId != 0L }
                current?.trafficHistory?.snapshot(sessionId, android.os.SystemClock.elapsedRealtime())
                    ?: LongArray(0)
            }

        override fun getServicePssBytes(): Long {
            // Measure the service's own address space on the Binder thread.
            // Android throttles ActivityManager queries for other processes.
            if (android.os.Binder.getCallingPid() == android.os.Process.myPid()) return -1L
            return runCatching {
                val info = android.os.Debug.MemoryInfo()
                android.os.Debug.getMemoryInfo(info)
                info.totalPss.toLong().takeIf { it > 0 }?.times(1024) ?: -1L
            }.getOrDefault(-1L)
        }

        override fun getDashboardProfiles(sessionId: Long): String =
            runBlocking(Dispatchers.Main.immediate) {
                data?.getDashboardProfiles(sessionId).orEmpty()
            }

        override fun getActiveChainProfileId(sessionId: Long): Long =
            runBlocking(Dispatchers.Main.immediate) {
                data?.getActiveChainProfileId(sessionId) ?: 0L
            }

        override fun getChainStatisticsPlan(sessionId: Long, profileId: Long): String =
            runBlocking(Dispatchers.Main.immediate) {
                data?.getChainStatisticsPlan(sessionId, profileId).orEmpty()
            }

        override fun getSelectorProbeTag(sessionId: Long, profileId: Long): String =
            runBlocking(Dispatchers.Main.immediate) {
                data?.getSelectorProbeTag(sessionId, profileId).orEmpty()
            }

        override fun selectManagedOutbound(sessionId: Long, group: String, tag: String): Int =
            runBlocking(Dispatchers.Main.immediate) {
                data?.selectManagedOutbound(sessionId, group, tag) ?: -1
            }

        override fun urlTest(): Int {
            val current = data?.proxy ?: error("core not started")
            if (data?.state?.connected != true) error("core not started")
            if (!current.profile.isRawCoreConfig()) {
                return try {
                    runBlocking { io.nekohasekai.sagernet.bg.proto.clashDelay() }
                } catch (e: Exception) {
                    error(Protocols.genFriendlyMsg(e.readableMessage))
                }
            }
            // Raw JSON configs may not expose our authenticated Clash controller.
            val root = current as? io.nekohasekai.sagernet.bg.proto.RootProxyInstance
            if (root != null) {
                try {
                    return io.nekohasekai.sagernet.bg.proto.LatencyPolicy.requirePositive(
                        root.urlTest(DataStore.connectionTestURL, io.nekohasekai.sagernet.bg.proto.LATENCY_TEST_TIMEOUT_MS)
                    )
                } catch (e: Exception) {
                    error(Protocols.genFriendlyMsg(e.readableMessage))
                }
            }
            if (data?.proxy?.isInitialized() != true) {
                error("core not started")
            }
            try {
                return io.nekohasekai.sagernet.bg.proto.LatencyPolicy.requirePositive(
                    data!!.proxy!!.box.urlTest(DataStore.connectionTestURL, io.nekohasekai.sagernet.bg.proto.LATENCY_TEST_TIMEOUT_MS)
                )
            } catch (e: Exception) {
                error(Protocols.genFriendlyMsg(e.readableMessage))
            }
        }

        fun stateChanged(s: State, msg: String?) {
            val sessionId = if (s.connected) data?.selectorSessionId ?: 0L else 0L
            val eventAt = android.os.SystemClock.elapsedRealtimeNanos()
            launch {
                val profileName = profileName
                broadcast { if (callbackIdMap[it] != SagerConnection.CONNECTION_ID_SERVICE_CONTROL) it.stateChanged(s.ordinal, profileName, msg, sessionId, eventAt) }
            }
            serviceControlChanged()
        }

        fun selectorUpdated(id: Long) = launch {
            broadcast { it.cbSelectorUpdate(id) }
        }

        fun missingPlugin(pluginName: String) = launch {
            val profileName = profileName
            broadcast { it.missingPlugin(profileName, pluginName) }
        }

        override fun close() {
            callbacks.kill()
            cancel()
            data = null
        }
    }

    interface Interface {
        val data: Data
        val tag: String
        fun createNotification(profileName: String): ServiceNotification

        fun onBind(intent: Intent): IBinder? =
            if (intent.action == Action.SERVICE) data.binder else null

        fun reload(routingChanged: Boolean = false) {
            if (this is RootService && Looper.myLooper() != Looper.getMainLooper()) {
                val owner = data.proxy
                runOnMainDispatcher {
                    if (!data.destroyed && data.proxy === owner) reload(routingChanged)
                }
                return
            }
            if (data.destroyed || data.state == State.Stopping ||
                (routingChanged && !data.state.canStop)) return
            // Validate and apply the same requested profile, even if the UI changes
            // its persisted selection while this reload is being processed.
            val requestedId = DataStore.selectedProxy
            if (requestedId == 0L) {
                if (data.adoptionInProgress) data.cancelPendingBoot = true
                stopRunner(false, (this as Context).getString(R.string.profile_empty))
                return
            }
            val requested = SagerDatabase.proxyDao.getById(requestedId)
            if (requested == null) {
                if (DataStore.selectedProxy == requestedId) DataStore.selectedProxy = 0L
                if (data.adoptionInProgress) data.cancelPendingBoot = true
                stopRunner(false, (this as Context).getString(R.string.profile_empty))
                return
            }
            if (!routingChanged && canReloadSelector(requested)) {
                val owner = data.proxy
                val ent = requested
                val tag = owner?.config?.selectorProfileTags?.get(ent.id)
                if (owner != null && !tag.isNullOrBlank()) {
                    val accepted = runCatching { owner.box.selectOutbound(tag) }.getOrDefault(false)
                    if (accepted) {
                        val title = ServiceNotification.genTitle(ent)
                        DataStore.currentProfile = ent.id
                        owner.displayProfileName = title
                        data.binder.stateChanged(State.Connected, null)
                        data.binder.selectorUpdated(ent.id)
                        data.binder.launch {
                            if (data.proxy === owner && data.state == State.Connected &&
                                DataStore.currentProfile == ent.id) {
                                data.notification?.postNotificationTitle(title)
                            }
                        }
                        Logs.i("Selector: active profile changed to ${ent.id}")
                        return
                    }
                    Logs.w("Selector: core rejected profile selection; restarting session")
                }
            }
            val s = data.state
            if (s == State.Waiting && !io.nekohasekai.sagernet.bg.root.ServiceControl.hasStartRule(
                    io.nekohasekai.sagernet.bg.root.ServiceControl.toJson())) {
                stopRunner(false)
                return
            }
            when {
                s == State.Stopped -> startRunner()
                s.canStop -> stopRunner(true)
                else -> Logs.w("Illegal state $s when invoking use")
            }
        }

        fun newProxyInstance(profile: ProxyEntity): ProxyInstance = ProxyInstance(profile, this)

        fun canReloadSelector(ent: ProxyEntity? = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)): Boolean {
            // ROOT runs an external core; the in-process selector API cannot switch its outbound.
            // Use the normal service restart instead of silently treating the selection as applied.
            val owner = data.proxy ?: return false
            if (owner is io.nekohasekai.sagernet.bg.proto.RootProxyInstance ||
                data.state != State.Connected || !owner.isInitialized()) return false
            val groupId = owner.config.selectorGroupId
            if (owner.config.managedServiceMode != DataStore.serviceMode) return false
            if (groupId < 0) return false
            if (ent == null) return false
            if (ent.id == DataStore.currentProfile || ent.groupId != groupId ||
                SagerDatabase.groupDao.getById(groupId)?.isSelector != true) return false
            val tag = owner.config.selectorProfileTags[ent.id] ?: return false
            // An edited profile must be rebuilt rather than selecting stale runtime options.
            val running = owner.config.trafficMap[tag]?.firstOrNull { it.id == ent.id } ?: return false
            if (running.requireBean() != ent.requireBean() ||
                running.displayName() != ent.displayName()) return false
            // Full-config overrides are merged from the startup profile, not
            // from the selected member. A change requires a fresh config.
            if (!io.nekohasekai.sagernet.fmt.SelectorRoutingPolicy.sameConfigOverride(
                    owner.profile.requireBean().customConfigJson, ent.requireBean().customConfigJson)) return false
            // Explicit rules referencing the original or requested profile may depend
            // on the generated main-profile mapping. Preserve their restart semantics.
            val routeInputs = runCatching { io.nekohasekai.sagernet.database.RouteProfiles.activeInputs() }
                .getOrNull() ?: return false
            if (owner.config.routingProfileId != routeInputs.id) return false
            if (routeInputs.rules.any {
                    it.enabled && (it.outbound == owner.config.mainEntId || it.outbound == ent.id)
                }) return false
            return true
        }

        suspend fun startProcesses() {
            data.proxy!!.launch()
        }

        fun startRunner() {
            this as Context
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(Intent(this, javaClass))
            else startService(Intent(this, javaClass))
        }

        suspend fun beforeStopProcesses() {}

        fun killProcesses() {
            data.networkReconnectJob?.cancel()
            data.networkReconnectJob = null
            val listener = data.networkListenerKey
            data.networkListenerKey = null
            if (listener != null) runOnDefaultDispatcher {
                DefaultNetworkListener.stop(listener)
            }
            try {
                data.proxy?.close()
            } finally {
                val lock = wakeLock
                wakeLock = null
                if (lock?.isHeld == true) lock.release()
            }
        }

        fun stopRunner(restart: Boolean = false, msg: String? = null) {
            if (this is RootService && Looper.myLooper() != Looper.getMainLooper()) {
                val owner = data.proxy
                runOnMainDispatcher {
                    if (!data.destroyed && data.proxy === owner) stopRunner(restart, msg)
                }
                return
            }
            if (data.destroyed) return
            if (data.state == State.Stopping) {
                // A user stop or permission revocation must win over a pending reconnect.
                if (!restart) {
                    data.restartAfterStop = false
                    data.nextRootStartWaiting = null
                    data.nextRootPolicyHandoff = null
                }
                return
            }
            data.restartAfterStop = restart
            data.nextRootPolicyHandoff = null
            if (restart && data.adoptionInProgress) data.cancelPendingBoot = true
            val rootOwner = data.proxy as? io.nekohasekai.sagernet.bg.proto.RootProxyInstance
            data.nextRootStartWaiting = if (restart && rootOwner != null)
                RootLifecyclePolicy.restartWaiting(data.state, rootOwner.startWaitingOverride)
            else null
            data.selectorSessionId = 0L
            if (this is VpnService) Logs.i("VPN service stop: state=${data.state}, restart=$restart, error=${msg != null}")
            data.networkReconnectJob?.cancel()
            data.networkReconnectJob = null
            if (DataStore.baseService === this) DataStore.baseService = null
            if (DataStore.vpnService === this) DataStore.vpnService = null
            this as Service
            data.changeState(State.Stopping)
            // Keep ROOT foreground until native cleanup completes. Other service
            // types retain their existing notification lifecycle.
            val root = this is RootService
            if (!root) removeServiceNotification()

            data.stoppingJob = runOnMainDispatcher {
                var stopMessage = msg
                try {
                    try {
                        data.connectingJob?.cancelAndJoin()
                        beforeStopProcesses()
                    } finally {
                        killProcesses()
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    if (root) {
                        // A failed or unconfirmed native shutdown must not
                        // automatically create another ROOT session.
                        data.restartAfterStop = false
                        data.nextRootStartWaiting = null
                        data.nextRootPolicyHandoff = null
                        stopMessage = listOfNotNull(msg, e.readableMessage).joinToString("\n")
                    }
                } finally {
                    data.proxy = null
                    data.adoptionInProgress = false
                    data.cancelPendingBoot = false
                    removeServiceNotification()
                    var resume = data.restartAfterStop && !data.destroyed
                    if (root && resume) {
                        // Revalidate the latest policy after cleanup, not only
                        // the preferences seen when Reload was requested.
                        val sameService = SagerConnection.serviceClass == this@Interface.javaClass
                        val hasStartRule = ServiceControl.hasStartRule(ServiceControl.toJson())
                        resume = RootLifecyclePolicy.canRestart(
                            data.nextRootStartWaiting, hasStartRule, sameService)
                        Logs.i("ROOT reload: restart=$resume waiting=${data.nextRootStartWaiting} sameService=$sameService hasStartRule=$hasStartRule")
                    }
                    data.restartAfterStop = false
                    if (!resume) {
                        data.nextRootStartWaiting = null
                        data.nextRootPolicyHandoff = null
                    }
                    // Keep the ROOT receiver registered during a successful
                    // in-service restart; no gap waiting for Android to deliver
                    // a new start Intent after the old session has stopped.
                    if (!root || !resume) releaseServiceReceiver()
                    if (!data.destroyed) {
                        data.changeState(State.Stopped, stopMessage)
                        if (resume && root) startSession()
                        else if (resume) startRunner()
                        else stopSelf()
                    }
                }
            }
        }

        fun removeServiceNotification() {
            val notification = data.notification
            data.notification = null
            try { notification?.destroy() } catch (e: Exception) { Logs.w(e) }
        }

        fun releaseServiceReceiver() {
            if (data.closeReceiverRegistered) {
                data.closeReceiverRegistered = false
                try { (this as Context).unregisterReceiver(data.receiver) }
                catch (_: IllegalArgumentException) {}
            }
        }

        fun cleanupOnDestroy(deferProcessCleanup: Boolean = false) {
            data.selectorSessionId = 0L
            data.trafficHistory.setSession(0L)
            data.restartAfterStop = false
            data.nextRootStartWaiting = null
            data.nextRootPolicyHandoff = null
            data.networkReconnectJob?.cancel()
            data.networkReconnectJob = null
            data.connectingJob?.cancel()
            removeServiceNotification()
            releaseServiceReceiver()
            if (DataStore.baseService === this) DataStore.baseService = null
            if (DataStore.vpnService === this) DataStore.vpnService = null
            if (!deferProcessCleanup && data.proxy != null) {
                try { killProcesses() } catch (e: Exception) { Logs.w(e) }
                data.proxy = null
            }
            data.changeState(State.Stopped)
            data.binder.close()
        }

        fun persistStats() {
            // TODO NEW save app stats?
        }

        // networks
        var upstreamInterfaceName: String?

        suspend fun preInit() {
            val owner = data.proxy ?: return
            val key = Any()
            data.networkListenerKey = key
            upstreamInterfaceName = null
            // ROOT uses its own native interface monitor; the app's embedded
            // libcore reset cannot reach the external process.
            val ordinaryVpn = this is VpnService
            val externalRoot = owner is io.nekohasekai.sagernet.bg.proto.RootProxyInstance
            var previous: Network? = null
            var previousDns: UpstreamDnsSnapshot? = null
            var previousValidated: Boolean? = null
            var lost = false
            // Keep a pending physical change through DNS-only callbacks that reschedule the debounce.
            var pendingPhysicalRefresh = false
            var refreshRevision = 0L
            fun invalidateDiskScope() {
                if (owner.profile.type == ProxyEntity.TYPE_CONFIG || owner.profile.isRawCoreConfig()) return
                // Never clear the live database here. Rotate its next-start
                // identity even when the user stops before debounce completes.
                if (ordinaryVpn && DataStore.dnsCacheStorage == "persistent") {
                    DataStore.dnsCacheGeneration = java.util.UUID.randomUUID().toString()
                } else if (externalRoot &&
                    io.nekohasekai.sagernet.fmt.PersistentDnsPolicy.invalidateRootScopeOnHandover(
                        DataStore.dnsRootCacheStorage == "persistent",
                        DataStore.configurationStore.getBoolean("startOnBoot", false))) {
                    DataStore.dnsRootCacheGeneration = java.util.UUID.randomUUID().toString()
                }
            }
            val main = Handler(Looper.getMainLooper())
            DefaultNetworkListener.start(key) { network ->
                val link = network?.let { SagerNet.connectivity.getLinkProperties(it) }
                val dns = link?.let {
                    UpstreamDnsSnapshot(
                        it.dnsServers.mapNotNull { address -> address.hostAddress },
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.isPrivateDnsActive else false,
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.privateDnsServerName else null
                    )
                }
                val capabilities = network?.let { SagerNet.connectivity.getNetworkCapabilities(it) }
                val physical = VpnDnsCacheNetwork.accepts(capabilities)
                val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                main.post {
                    if (data.networkListenerKey !== key || data.proxy !== owner || !data.state.canStop) return@post
                    // A VPN, vanished network or incomplete link is not a
                    // usable physical upstream. Preserve loss until restoration.
                    val name = link?.interfaceName
                    if (network == null || !physical || name.isNullOrBlank()) {
                        previousValidated = null
                        SagerNet.underlyingNetwork = null
                        if (previous != null && !lost) {
                            lost = true
                            refreshRevision++
                            invalidateDiskScope()
                            if (ordinaryVpn) {
                                Logs.i("VPN reconnect: upstream lost ($previous); waiting for network")
                            } else if (externalRoot) {
                                Logs.i("ROOT upstream lost; native core monitors interface availability")
                            }
                        }
                        if (ordinaryVpn) {
                            if (data.state == State.Connected) (this as VpnService).updateUnderlyingNetwork()
                            data.networkReconnectJob?.cancel()
                            data.networkReconnectJob = null
                        }
                        return@post
                    }
                    SagerNet.underlyingNetwork = network
                    val oldName = upstreamInterfaceName
                    val oldNetwork = previous
                    val restored = lost
                    val validationRegained = oldNetwork == network && oldName == name && !restored &&
                        previousValidated == false && validated == true
                    previousValidated = validated
                    val dnsChanged = UpstreamDnsSnapshot.changed(previousDns, dns)
                    previousDns = dns
                    upstreamInterfaceName = name
                    previous = network
                    lost = false
                    val physicalChanged = oldNetwork != null && (restored || oldNetwork != network || oldName != name)
                    val managedModernDnsChanged = dnsChanged && !owner.profile.isRawCoreConfig()
                    if (physicalChanged || managedModernDnsChanged) {
                        refreshRevision++
                        invalidateDiskScope()
                    }
                    if (ordinaryVpn && data.state == State.Connected && (oldNetwork == null || physicalChanged))
                        (this as VpnService).updateUnderlyingNetwork()
                    if (externalRoot) {
                        if (validationRegained) {
                            (owner as io.nekohasekai.sagernet.bg.proto.RootProxyInstance)
                                .onRecoveryPowerChanged(refill = true)
                        }
                        if (oldNetwork != null && (restored || oldNetwork != network || oldName != name)) {
                            Logs.i("ROOT upstream changed: $oldName -> $name, restored=$restored; native core owns socket recovery")
                        }
                        return@post
                    }
                    if (!ordinaryVpn) {
                        if (oldName != null && oldName != name && DataStore.networkChangeResetConnections) {
                            Logs.d("Network changed: $oldName -> $name")
                            io.nekohasekai.sagernet.bg.core.resetCoreConnections()
                        }
                        return@post
                    }
                    if (validationRegained && data.state == State.Connected && owner.isBoxInitialized()) {
                        val embedded = owner.box as? io.nekohasekai.sagernet.bg.core.LibcoreBox
                        if (embedded != null) {
                            data.binder.launch {
                                if (data.networkListenerKey !== key || data.proxy !== owner ||
                                    data.state != State.Connected || previous != network || lost) return@launch
                                try {
                                    withContext(Dispatchers.IO) { embedded.notifyUnderlayRestored() }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logs.w("VPN recovery: underlay notification failed", e)
                                }
                            }
                        }
                    }
                    if (oldNetwork == null) return@post
                    if (physicalChanged) pendingPhysicalRefresh = true
                    if (!physicalChanged && !managedModernDnsChanged) return@post
                    Logs.i("VPN reconnect: $oldName ($oldNetwork) -> $name ($network), restored=$restored, dnsChanged=$managedModernDnsChanged")
                    data.networkReconnectJob?.cancel()
                    if (!DataStore.networkChangeResetConnections) return@post
                    val revision = refreshRevision
                    data.networkReconnectJob = data.binder.launch {
                        // Coalesce handovers, then allow a startup already in progress to finish.
                        delay(900)
                        while (data.proxy === owner && data.networkListenerKey === key &&
                            data.state == State.Connecting) delay(250)
                        if (data.proxy === owner && data.networkListenerKey === key &&
                            data.state == State.Connected && !lost && previous == network &&
                            refreshRevision == revision && DataStore.networkChangeResetConnections && DataStore.serviceMode == Key.MODE_VPN) {
                            // Raw configurations and external processes may have their own
                            // network lifecycle. Keep their proven full-restart path.
                            val embedded = if (owner.isBoxInitialized())
                                owner.box as? io.nekohasekai.sagernet.bg.core.LibcoreBox else null
                            // A persistent database has an immutable scope marker for
                            // its lifetime. Do not write answers from the new network
                            // under the old scope, even after clearing the DNS cache.
                            val persistentCacheRequested = DataStore.dnsCacheStorage == "persistent" &&
                                !owner.profile.isRawCoreConfig() && owner.profile.type != ProxyEntity.TYPE_CONFIG
                            val refreshInPlace = DataStore.vpnInPlaceNetworkRefresh &&
                                !persistentCacheRequested &&
                                !owner.profile.isRawCoreConfig() &&
                                owner.config.externalIndex.all { it.chain.isEmpty() }
                            if (refreshInPlace && embedded != null) {
                                try {
                                    val physicalRefresh = pendingPhysicalRefresh
                                    withContext(Dispatchers.IO) {
                                        embedded.refreshNetworkForAndroid(network.toString(), name, physicalRefresh)
                                    }
                                    if (data.proxy !== owner || data.networkListenerKey !== key ||
                                        data.state != State.Connected || lost || previous != network ||
                                        refreshRevision != revision) return@launch
                                    pendingPhysicalRefresh = false
                                    Logs.i("VPN reconnect: in-place network reset completed on $name ($network), physicalChanged=$physicalRefresh")
                                    data.networkReconnectJob = null
                                    return@launch
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logs.w("VPN reconnect: in-place reset failed; falling back to restart", e)
                                }
                            }
                            // A newer handover or stop may have arrived during the native call.
                            if (data.proxy !== owner || data.networkListenerKey !== key ||
                                data.state != State.Connected || lost || previous != network ||
                                refreshRevision != revision || !DataStore.networkChangeResetConnections ||
                                DataStore.serviceMode != Key.MODE_VPN) return@launch
                            data.networkReconnectJob = null
                            Logs.i("VPN reconnect: restarting active session on $name ($network)")
                            stopRunner(restart = true)
                        }
                    }
                }
            }
        }

        var wakeLock: PowerManager.WakeLock?
        fun acquireWakeLock()

        suspend fun lateInit() {
            wakeLock?.apply {
                release()
                wakeLock = null
            }

            if (DataStore.acquireWakeLock) {
                acquireWakeLock()
                data.notification?.postNotificationWakeLockStatus(true)
            } else {
                data.notification?.postNotificationWakeLockStatus(false)
            }
        }

        fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
            startSession(
                adoptOnly = this is RootService && intent?.action == RootService.ACTION_ADOPT_BOOT,
                waitForBoot = intent?.getBooleanExtra(RootService.EXTRA_WAIT_FOR_BOOT, false) == true
            )

        // Called only on service Main, by Android or by a verified ROOT reload.
        private fun startSession(adoptOnly: Boolean = false, waitForBoot: Boolean = false): Int {
            if (data.destroyed || data.state != State.Stopped) return Service.START_NOT_STICKY
            val gate = runCatching { io.nekohasekai.sagernet.database.BackupRestoreGate.tryAcquire() }
                .onFailure { Logs.w(it) }.getOrNull()
            if (gate == null) {
                Logs.w("Service start refused while backup restore is in progress")
                (this as Service).stopSelf()
                return Service.START_NOT_STICKY
            }
            return gate.use { startSessionUnlocked(adoptOnly, waitForBoot) }
        }

        private fun startSessionUnlocked(adoptOnly: Boolean, waitForBoot: Boolean): Int {
            val data = data
            if (data.destroyed || data.state != State.Stopped) return Service.START_NOT_STICKY
            DataStore.baseService = this
            data.restartAfterStop = false
            data.adoptionInProgress = adoptOnly
            data.cancelPendingBoot = false
            // Capture before reading the selected profile or generating its config.
            val bootRevision = if (this is RootService && !adoptOnly &&
                DataStore.configurationStore.getBoolean("startOnBoot", false))
                io.nekohasekai.sagernet.bg.root.RootBootInputs.capture() else null
            val requestedMode = DataStore.serviceMode
            val profile = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
            this as Context
            if (profile == null) { // gracefully shutdown: https://stackoverflow.com/q/47337857/2245107
                data.notification = createNotification("")
                stopRunner(false, getString(R.string.profile_empty))
                return Service.START_NOT_STICKY
            }

            val proxy = newProxyInstance(profile)
            if (proxy is io.nekohasekai.sagernet.bg.proto.RootProxyInstance) {
                proxy.startWaitingOverride = data.nextRootStartWaiting
                proxy.serviceHandoff = data.nextRootPolicyHandoff
                proxy.bootInputRevision = bootRevision
            }
            data.nextRootStartWaiting = null
            data.nextRootPolicyHandoff = null
            data.proxy = proxy
            data.selectorSessionId = android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
            BootReceiver.enabled = DataStore.persistAcrossReboot ||
                io.nekohasekai.sagernet.bg.root.RootBoot.adoptionEnabled()
            if (!data.closeReceiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(Action.RELOAD)
                    addAction(Action.ROUTING_CHANGED)
                    addAction(Action.SELECTOR_CHANGED)
                    addAction(Action.SELECT_PROFILE)
                    addAction(Intent.ACTION_SHUTDOWN)
                    addAction(Action.CLOSE)
                    // addAction(Action.SWITCH_WAKE_LOCK)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                    }
                    addAction(Action.RESET_UPSTREAM_CONNECTIONS)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(
                        data.receiver,
                        filter,
                        "$packageName.SERVICE",
                        null,
                        Context.RECEIVER_EXPORTED
                    )
                } else {
                    registerReceiver(
                        data.receiver,
                        filter,
                        "$packageName.SERVICE",
                        null
                    )
                }
                data.closeReceiverRegistered = true
            }

            val rootStartup = proxy is io.nekohasekai.sagernet.bg.proto.RootProxyInstance
            val rootStartedAt = android.os.SystemClock.elapsedRealtime()
            var rootLastMark = rootStartedAt
            fun markRootStartup(stage: String) {
                if (!rootStartup) return
                val now = android.os.SystemClock.elapsedRealtime()
                Logs.i("ROOT service startup: $stage ${now - rootLastMark} ms (total ${now - rootStartedAt} ms)")
                rootLastMark = now
            }
            data.changeState(State.Connecting)
            data.connectingJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                try {
                    data.notification = createNotification(ServiceNotification.genTitle(profile))

                    // A destroyed ROOT service may still be completing native
                    // cleanup. Wait before touching any processes or configuration.
                    if (this@Interface is RootService) this@Interface.awaitPreviousCleanup()

                    if (adoptOnly) {
                        val revision = withContext(Dispatchers.IO) {
                            io.nekohasekai.sagernet.bg.root.RootDaemon.bootSnapshotRevision(profile.id)
                        }
                        if (revision == null) {
                            if (DataStore.selectedProxy != profile.id) {
                                reload()
                                return@launch
                            }
                            Logs.i("ROOT boot adoption: no current boot snapshot")
                            stopRunner(false)
                            return@launch
                        }
                    }

                    // Clear only our app's log, after previous-session cleanup and
                    // before the new core emits its startup diagnostics. Never clear
                    // Android logcat or erase logs on a mere network reset.
                    if (!adoptOnly && DataStore.clearLogsOnConnect) {
                        try {
                            libcore.Libcore.nekoLogClear()
                            Logs.i("New session: application log cleared")
                        } catch (e: Exception) {
                            Logs.w("Could not clear application log", e)
                        }
                    }
                    if (!adoptOnly) Executable.killAll()    // clean up old processes
                    markRootStartup("cleanup plugins")
                    preInit()
                    markRootStartup("preInit")
                    proxy.init()
                    check(DataStore.serviceMode == requestedMode &&
                        SagerConnection.serviceClass == this@Interface.javaClass &&
                        (proxy.config.managedServiceMode == null || proxy.config.managedServiceMode == requestedMode)) {
                        "Service mode changed during startup; reconnect in the selected mode"
                    }
                    markRootStartup("build profile config")

                    proxy.processes = GuardedProcessPool {
                        // A delayed plugin failure must not stop a replacement session.
                        if (data.proxy === proxy && data.state != State.Stopping && !data.destroyed) {
                            Logs.w(it)
                            stopRunner(false, it.readableMessage)
                        }
                    }

                    if (adoptOnly) {
                        val root = proxy as io.nekohasekai.sagernet.bg.proto.RootProxyInstance
                        // BOOT_COMPLETED can precede native readiness. Wait only
                        // for an existing session and never fall back to Start.
                        val deadline = android.os.SystemClock.elapsedRealtime() + if (waitForBoot) 45_000L else 0L
                        var adopted = false
                        do {
                            if (data.proxy !== proxy || data.destroyed || data.state != State.Connecting) return@launch
                            if (DataStore.selectedProxy != profile.id) {
                                reload()
                                return@launch
                            }
                            adopted = root.adoptBoot()
                            if (adopted || android.os.SystemClock.elapsedRealtime() >= deadline) break
                            kotlinx.coroutines.delay(1000L)
                        } while (true)
                        if (!adopted) {
                            if (DataStore.selectedProxy != profile.id) {
                                reload()
                                return@launch
                            }
                            Logs.i("ROOT boot adoption: no verified autonomous session")
                            stopRunner(false)
                            return@launch
                        }
                    } else startProcesses()
                    markRootStartup(if (adoptOnly) "adopt native session" else "start processes")
                    // Only a successfully started core (or ready Service Control
                    // supervisor) may replace the last confirmed profile.
                    if (data.proxy !== proxy || data.state != State.Connecting || data.destroyed)
                        return@launch
                    // A selection can be persisted between the initial DB read
                    // and receiver registration, or while native startup is in flight.
                    check(DataStore.serviceMode == requestedMode &&
                        SagerConnection.serviceClass == this@Interface.javaClass) {
                        "Service mode changed during startup; reconnect in the selected mode"
                    }
                    val latestSelection = DataStore.selectedProxy
                    if (latestSelection != profile.id) {
                        if (latestSelection > 0 && SagerDatabase.proxyDao.getById(latestSelection) != null)
                            stopRunner(true)
                        else stopRunner(false, getString(R.string.profile_empty))
                        return@launch
                    }
                    DataStore.currentProfile = profile.id
                    val rootProxy = proxy as? io.nekohasekai.sagernet.bg.proto.RootProxyInstance
                    val waiting = rootProxy?.waitingAtStart == true
                    if (rootProxy != null) data.rootHealth = if (waiting) RootHealth.INACTIVE else RootHealth.RUNNING
                    data.adoptionInProgress = false
                    data.changeState(if (waiting) State.Waiting else State.Connected)
                    if (proxy.config.selectorGroupId >= 0) data.binder.selectorUpdated(profile.id)
                    if (waiting) data.notification?.postServiceControlWaiting(true)
                    (proxy as? io.nekohasekai.sagernet.bg.proto.RootProxyInstance)?.startMonitoring()
                    markRootStartup(if (waiting) "waiting for conditions" else "connected")

                    lateInit()
                } catch (_: CancellationException) { // if the job was cancelled, it is canceller's responsibility to call stopRunner
                } catch (_: UnknownHostException) {
                    if (data.proxy === proxy && data.state == State.Connecting && !data.destroyed)
                        stopRunner(false, getString(R.string.invalid_server))
                } catch (e: PluginManager.PluginNotFoundException) {
                    if (data.proxy !== proxy || data.state != State.Connecting || data.destroyed) return@launch
                    Toast.makeText(this@Interface, e.readableMessage, Toast.LENGTH_SHORT).show()
                    Logs.w(e)
                    data.binder.missingPlugin(e.plugin)
                    stopRunner(false, null)
                } catch (exc: Throwable) {
                    // lateInit can fail after the Connected/Waiting transition.
                    if (data.proxy !== proxy || !data.state.canStop || data.destroyed) return@launch
                    if (exc.javaClass.name.endsWith("proxyerror")) {
                        // error from golang
                        Logs.w(exc.readableMessage)
                    } else {
                        Logs.w(exc)
                    }
                    stopRunner(
                        false, "${getString(R.string.service_failed)}: ${exc.readableMessage}"
                    )
                } finally {
                    data.connectingJob = null
                }
            }
            return Service.START_NOT_STICKY
        }
    }

}