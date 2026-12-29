package com.niefigger.hub.bg

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.*
import com.niefigger.hub.Action
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.aidl.IHubServiceCallback
import com.niefigger.hub.bg.proto.ProxyInstance
import com.niefigger.hub.bg.proto.isRawCoreConfig
import com.niefigger.hub.bg.root.RootHealth
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.util.android.broadcastReceiver
import com.niefigger.hub.util.logging.readableMessage
import kotlinx.coroutines.*
import com.niefigger.hub.Protocols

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
            dispatchServiceEvent(service, ctx, intent)
        }
        internal var lastDeviceIdle = NieFiggerHub.power.isDeviceIdleMode
        var closeReceiverRegistered = false

        val binder = Binder(this)
        var connectingJob: Job? = null
        internal var vpnTestStartupLease: java.io.Closeable? = null
        internal var stoppingJob: Job? = null
        internal var destroyed = false
        var networkListenerKey: Any? = null
        internal var userSelectionJob: Job? = null
        var networkReconnectJob: Job? = null
        @Volatile var restartAfterStop = false
        var nextRootStartWaiting: Boolean? = null
        internal var nextRootPolicyHandoff: String? = null
        internal var adoptionInProgress = false
        internal var cancelPendingBoot = false
        @Volatile var selectorSessionId: Long = 0L
        internal val trafficHistory = com.niefigger.hub.bg.proto.SessionTrafficBuffer()

        fun getDashboardProfiles(sessionId: Long): String = readDashboardProfiles(sessionId)

        fun getActiveChainProfileId(sessionId: Long): Long = readActiveChainProfileId(sessionId)

        fun getChainStatisticsPlan(sessionId: Long, profileId: Long): String = readChainStatisticsPlan(sessionId, profileId)

        fun getSelectorProbeTag(sessionId: Long, profileId: Long): String = readSelectorProbeTag(sessionId, profileId)

        fun selectManagedOutbound(sessionId: Long, group: String, tag: String): Int = applyManagedOutboundSelection(service, sessionId, group, tag)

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
            ProcessRuntimeState.serviceState = s
            binder.stateChanged(s, msg)
        }
    }

    class Binder(private var data: Data? = null) : IHubService.Stub(), CoroutineScope,
        AutoCloseable {
        private val callbackRegistry = ServiceCallbackRegistry()
        val callbackIdMap: MutableMap<IHubServiceCallback, Int> = callbackRegistry.callbackIdMap

        override val coroutineContext = Dispatchers.Main.immediate + Job()

        override fun getState(): Int = (data?.state ?: State.Idle).ordinal
        override fun getProfileName(): String = data?.proxy?.displayProfileName ?: "Idle"

        override fun registerCallback(cb: IHubServiceCallback, id: Int) {
            if (id == HubConnection.CONNECTION_ID_RESTART_BG) {
                Runtime.getRuntime().exit(0)
                return
            }
            callbackRegistry.registerCallback(cb, id)
        }

        suspend fun broadcast(work: (IHubServiceCallback) -> Unit) = callbackRegistry.broadcast(work)

        override fun unregisterCallback(cb: IHubServiceCallback) = callbackRegistry.unregisterCallback(cb)

        override fun getSelectorSessionId(): Long =
            runBlocking(Dispatchers.Main.immediate) {
                readSelectorSessionId(data)
            }

        override fun getDashboardSessionState(): LongArray =
            runBlocking(Dispatchers.Main.immediate) {
                readDashboardSessionState(data)
            }

        private fun serviceControlSnapshot(): LongArray = readServiceControlSnapshot(data)

        override fun getServiceControlSnapshot(): LongArray =
            runBlocking(Dispatchers.Main.immediate) { serviceControlSnapshot() }

        // Called on service Main; capture state and watermark before dispatch.
        fun serviceControlChanged() {
            val id = HubConnection.CONNECTION_ID_SERVICE_CONTROL
            if (!callbackIdMap.containsValue(id)) return
            val snapshot = serviceControlSnapshot()
            launch {
                broadcast { if (callbackIdMap[it] == id) it.serviceControlChanged(snapshot) }
            }
        }

        override fun getDashboardTrafficHistory(sessionId: Long): LongArray =
            runBlocking(Dispatchers.Main.immediate) {
                readDashboardTrafficHistory(data, sessionId)
            }

        override fun getServicePssBytes(): Long = readServicePssBytes()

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
                    runBlocking { com.niefigger.hub.bg.proto.clashDelay() }
                } catch (e: Exception) {
                    error(Protocols.genFriendlyMsg(e.readableMessage))
                }
            }
            // Raw JSON configs may not expose our authenticated Clash controller.
            val root = current as? com.niefigger.hub.bg.proto.RootProxyInstance
            if (root != null) {
                try {
                    return com.niefigger.hub.bg.proto.LatencyPolicy.requirePositive(
                        root.urlTest(DataStore.connectionTestURL, com.niefigger.hub.bg.proto.LATENCY_TEST_TIMEOUT_MS)
                    )
                } catch (e: Exception) {
                    error(Protocols.genFriendlyMsg(e.readableMessage))
                }
            }
            if (data?.proxy?.isInitialized() != true) {
                error("core not started")
            }
            try {
                val box = data!!.proxy!!.box
                val latency = com.niefigger.hub.bg.proto.LatencyPolicy.requirePositive(
                    box.urlTest(DataStore.connectionTestURL, com.niefigger.hub.bg.proto.LATENCY_TEST_TIMEOUT_MS)
                )
                // Embedded VPN only. A session snapshot does not attest the URL test's transport.
                if (box is com.niefigger.hub.bg.core.LibcoreBox) runCatching {
                    val snapshot = box.raw.masqueMetrics("proxy")
                    com.niefigger.hub.generator.warp.MasqueTrace.decode(snapshot)?.let {
                        com.niefigger.hub.util.logging.Logs.i("Session snapshot · $it")
                    }
                }
                return latency
            } catch (e: Exception) {
                error(Protocols.genFriendlyMsg(e.readableMessage))
            }
        }

        fun stateChanged(s: State, msg: String?) {
            val sessionId = if (s.connected) data?.selectorSessionId ?: 0L else 0L
            val eventAt = android.os.SystemClock.elapsedRealtimeNanos()
            launch {
                val profileName = profileName
                broadcast { if (callbackIdMap[it] != HubConnection.CONNECTION_ID_SERVICE_CONTROL) it.stateChanged(s.ordinal, profileName, msg, sessionId, eventAt) }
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
            callbackRegistry.kill()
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

        fun reload(routingChanged: Boolean = false) = reloadSelectedProfile(routingChanged)

        fun newProxyInstance(profile: ProxyEntity): ProxyInstance = ProxyInstance(profile, this)

        fun canReloadSelector(ent: ProxyEntity? = HubDatabase.proxyDao.getById(DataStore.selectedProxy)): Boolean = isSelectorReloadEligible(ent)

        suspend fun startProcesses() {
            data.proxy!!.launch()
        }

        fun startRunner() {
            this as Context
            startForegroundService(Intent(this, javaClass))
        }

        suspend fun beforeStopProcesses() {}

        fun killProcesses() = releaseSessionProcesses()

        fun stopRunner(restart: Boolean = false, msg: String? = null) = stopServiceSession(restart, msg)

        fun removeServiceNotification() = releaseSessionNotification()

        fun releaseServiceReceiver() = unregisterServiceEvents()

        fun cleanupOnDestroy(deferProcessCleanup: Boolean = false) = releaseDestroyedSession(deferProcessCleanup)

        fun persistStats() {
            // TODO NEW save app stats?
        }

        // networks
        var upstreamInterfaceName: String?

        suspend fun preInit() = startNetworkObservation()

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

        fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = startServiceSession(intent)

    }

}