package com.niefigger.hub.bg

import com.niefigger.hub.util.android.serviceErrorMessage
import androidx.core.content.ContextCompat
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.widget.Toast
import com.niefigger.hub.BootReceiver
import com.niefigger.hub.R
import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.bg.root.RootHealth
import com.niefigger.hub.bg.root.RootLifecyclePolicy
import com.niefigger.hub.bg.root.ServiceControl
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.runOnMainDispatcher
import com.niefigger.hub.plugin.PluginManager
import kotlinx.coroutines.*
import java.net.UnknownHostException

/** Start/stop orchestration for the existing Android service and its single session owner. */
internal fun BaseService.Interface.stopServiceSession(restart: Boolean, msg: String?) {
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
    if (this is VpnService) handshakeUnderlay?.invalidate()
    data.restartAfterStop = restart
    data.nextRootPolicyHandoff = null
    if (restart && data.adoptionInProgress) data.cancelPendingBoot = true
    val rootOwner = data.proxy as? com.niefigger.hub.bg.proto.RootProxyInstance
    data.nextRootStartWaiting = if (restart && rootOwner != null)
        RootLifecyclePolicy.restartWaiting(data.state, rootOwner.startWaitingOverride)
    else null
    data.selectorSessionId = 0L
    if (this is VpnService) Logs.i("VPN service stop: state=${data.state}, restart=$restart, error=${msg != null}")
    data.userSelectionJob?.cancel()
    data.userSelectionJob = null
    data.networkReconnectJob?.cancel()
    data.networkReconnectJob = null
    if (ProcessRuntimeState.baseService === this) ProcessRuntimeState.baseService = null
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
            releaseVpnTestStartupLease()
            if (ProcessRuntimeState.vpnService === this@stopServiceSession) ProcessRuntimeState.vpnService = null
            data.proxy = null
            data.adoptionInProgress = false
            data.cancelPendingBoot = false
            removeServiceNotification()
            var resume = data.restartAfterStop && !data.destroyed
            if (root && resume) {
                // Revalidate the latest policy after cleanup, not only
                // the preferences seen when Reload was requested.
                val sameService = HubConnection.serviceClass == this@stopServiceSession.javaClass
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

internal fun BaseService.Interface.startServiceSession(intent: Intent?): Int =
    startSession(
        adoptOnly = this is RootService && intent?.action == RootService.ACTION_ADOPT_BOOT,
        waitForBoot = intent?.getBooleanExtra(RootService.EXTRA_WAIT_FOR_BOOT, false) == true
    )

// Called only on service Main, by Android or by a verified ROOT reload.
private fun BaseService.Interface.startSession(adoptOnly: Boolean = false, waitForBoot: Boolean = false): Int {
    if (data.destroyed || data.state != State.Stopped) return Service.START_NOT_STICKY
    val gate = runCatching { com.niefigger.hub.database.BackupRestoreGate.tryAcquire() }
        .onFailure { Logs.w(it) }.getOrNull()
    if (gate == null) {
        Logs.w("Service start refused while backup restore is in progress")
        (this as Service).stopSelf()
        return Service.START_NOT_STICKY
    }
    return gate.use { startSessionUnlocked(adoptOnly, waitForBoot) }
}

private fun BaseService.Interface.startSessionUnlocked(adoptOnly: Boolean, waitForBoot: Boolean): Int {
    val data = data
    if (data.destroyed || data.state != State.Stopped) return Service.START_NOT_STICKY
    ProcessRuntimeState.baseService = this
    data.restartAfterStop = false
    data.adoptionInProgress = adoptOnly
    data.cancelPendingBoot = false
    // Capture before reading the selected profile or generating its config.
    val bootRevision = if (this is RootService && !adoptOnly &&
        DataStore.configurationStore.getBoolean("startOnBoot", false))
        com.niefigger.hub.bg.root.RootBootInputs.capture() else null
    val requestedMode = DataStore.serviceMode
    val profile = HubDatabase.proxyDao.getById(DataStore.selectedProxy)
    this as Context
    if (profile == null) { // gracefully shutdown: https://stackoverflow.com/q/47337857/2245107
        data.notification = createNotification("")
        stopRunner(false, getString(R.string.profile_empty))
        return Service.START_NOT_STICKY
    }

    val proxy = newProxyInstance(profile)
    if (proxy is com.niefigger.hub.bg.proto.RootProxyInstance) {
        proxy.startWaitingOverride = data.nextRootStartWaiting
        proxy.serviceHandoff = data.nextRootPolicyHandoff
        proxy.bootInputRevision = bootRevision
    }
    data.nextRootStartWaiting = null
    data.nextRootPolicyHandoff = null
    data.proxy = proxy
    data.selectorSessionId = android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
    BootReceiver.enabled = DataStore.persistAcrossReboot ||
        com.niefigger.hub.bg.root.RootBoot.adoptionEnabled()
    registerServiceEvents(data)

    val rootStartup = proxy is com.niefigger.hub.bg.proto.RootProxyInstance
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

            // Temporary cores in main (and any other process) must finish
            // closing their sockets before the VPN creates a new TUN.
            if (this@startSessionUnlocked is VpnService) {
                Logs.d("VPN URL Test barrier: draining temporary cores")
                data.vpnTestStartupLease = VpnTestStartupBarrier.gate.acquireStartup()
                Logs.d("VPN URL Test barrier: drained; startup admitted")
            }

            // A destroyed ROOT service may still be completing native
            // cleanup. Wait before touching any processes or configuration.
            if (this@startSessionUnlocked is RootService) this@startSessionUnlocked.awaitPreviousCleanup()

            if (adoptOnly) {
                val revision = withContext(Dispatchers.IO) {
                    com.niefigger.hub.bg.root.RootDaemon.bootSnapshotRevision(profile.id)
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
                    libcore.Libcore.hubLogClear()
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
                HubConnection.serviceClass == this@startSessionUnlocked.javaClass &&
                (proxy.config.managedServiceMode == null || proxy.config.managedServiceMode == requestedMode)) {
                "Service mode changed during startup; reconnect in the selected mode"
            }
            if (proxy.config.userSelectionDigests.isNotEmpty()) {
                check(withContext(Dispatchers.IO) { proxy.config.selectionsCurrent() }) { "Selection changed during setup" }
                watchUserSelections()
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
                val root = proxy as com.niefigger.hub.bg.proto.RootProxyInstance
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
                HubConnection.serviceClass == this@startSessionUnlocked.javaClass) {
                "Service mode changed during startup; reconnect in the selected mode"
            }
            if (proxy.config.userSelectionDigests.isNotEmpty()) {
                check(withContext(Dispatchers.IO) { proxy.config.selectionsCurrent() }) { "Selection changed during startup" }
                if (data.proxy !== proxy || data.state != State.Connecting || data.destroyed) return@launch
            }
            val latestSelection = DataStore.selectedProxy
            if (latestSelection != profile.id) {
                if (latestSelection > 0 && HubDatabase.proxyDao.getById(latestSelection) != null)
                    stopRunner(true)
                else stopRunner(false, getString(R.string.profile_empty))
                return@launch
            }
            DataStore.currentProfile = profile.id
            val rootProxy = proxy as? com.niefigger.hub.bg.proto.RootProxyInstance
            val waiting = rootProxy?.waitingAtStart == true
            if (rootProxy != null) data.rootHealth = if (waiting) RootHealth.INACTIVE else RootHealth.RUNNING
            data.adoptionInProgress = false
            data.changeState(if (waiting) State.Waiting else State.Connected)
            // The native main box and its protect listener are now ready.
            // Failure/cancellation keeps the lease until stop cleanup.
            releaseVpnTestStartupLease()
            if (proxy.config.selectorGroupId >= 0) data.binder.selectorUpdated(profile.id)
            if (waiting) data.notification?.postServiceControlWaiting(true)
            (proxy as? com.niefigger.hub.bg.proto.RootProxyInstance)?.startMonitoring()
            markRootStartup(if (waiting) "waiting for conditions" else "connected")

            lateInit()
        } catch (_: CancellationException) { // if the job was cancelled, it is canceller's responsibility to call stopRunner
        } catch (_: UnknownHostException) {
            if (data.proxy === proxy && data.state == State.Connecting && !data.destroyed)
                stopRunner(false, getString(R.string.invalid_server))
        } catch (e: PluginManager.PluginNotFoundException) {
            if (data.proxy !== proxy || data.state != State.Connecting || data.destroyed) return@launch
            Toast.makeText(this@startSessionUnlocked, e.readableMessage, Toast.LENGTH_SHORT).show()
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
            val localized = ContextCompat.getContextForLanguage(this@startSessionUnlocked as Context)
            stopRunner(
                false, localized.getString(R.string.service_failed, localized.serviceErrorMessage(exc.readableMessage))
            )
        } finally {
            data.connectingJob = null
        }
    }
    return Service.START_NOT_STICKY
}
