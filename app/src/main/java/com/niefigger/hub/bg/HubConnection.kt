package com.niefigger.hub.bg

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import com.niefigger.hub.Action
import com.niefigger.hub.Key
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.aidl.IHubServiceCallback
import com.niefigger.hub.aidl.SpeedDisplayData
import com.niefigger.hub.aidl.TrafficData
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.coroutines.runOnMainDispatcher

class HubConnection(
    private var connectionId: Int,
    private var listenForDeath: Boolean = false
) : ServiceConnection, IBinder.DeathRecipient {

    companion object {
        val serviceClass
            get() = when (DataStore.serviceMode) {
                Key.MODE_PROXY -> io.nekohasekai.sagernet.bg.ProxyService::class
                Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS -> io.nekohasekai.sagernet.bg.RootService::class
                Key.MODE_VPN -> io.nekohasekai.sagernet.bg.VpnService::class
                else -> throw UnknownError()
            }.java

        const val CONNECTION_ID_SHORTCUT = 0
        const val CONNECTION_ID_TILE = 1
        const val CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND = 2
        const val CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND = 3
        const val CONNECTION_ID_RESTART_BG = 4
        const val CONNECTION_ID_SERVICE_CONTROL = 5
        const val CONNECTION_ID_AUTO_SELECT_DETAILS = 6

        var restartingApp = false
    }

    interface Callback {
        // smaller IHubServiceCallback

        fun cbSpeedUpdate(stats: SpeedDisplayData) {}
        fun cbTrafficUpdate(data: TrafficData) {}
        fun cbSelectorUpdate(id: Long) {}
        fun cbServiceControlChanged(snapshot: LongArray) {}

        fun stateChanged(state: BaseService.State, profileName: String?, msg: String?)
        fun stateChangedWithSession(state: BaseService.State, profileName: String?, msg: String?, sessionId: Long) {
            stateChanged(state, profileName, msg)
        }

        fun missingPlugin(profileName: String, pluginName: String) {}

        fun onServiceConnected(service: IHubService)

        /**
         * Different from Android framework, this method will be called even when you call `detachService`.
         */
        fun onServiceDisconnected() {}
        fun onBinderDied() {}
    }

    private var connectionActive = false
    private var callbackRegistered = false
    @Volatile private var callback: Callback? = null
    @Volatile private var serviceCallback: IHubServiceCallback? = null
    private var lastStateEventAt = 0L
    private var lastControlEventAt = 0L

    fun noteServiceControlSnapshot(source: IHubService, at: Long): Boolean {
        if (service !== source || at <= lastControlEventAt) return false
        lastControlEventAt = at
        return true
    }

    fun noteStateSnapshot(source: IHubService, at: Long): Boolean {
        if (service !== source || at <= lastStateEventAt) return false
        lastStateEventAt = at
        return true
    }

    // Each binding gets its own stub: callbacks queued by an old service
    // cannot update the UI after a reconnect.
    private fun newServiceCallback() = object : IHubServiceCallback.Stub() {

        override fun stateChanged(state: Int, profileName: String?, msg: String?, sessionId: Long, eventAt: Long) {
            val s = BaseService.State.values().getOrNull(state) ?: return
            val source = this
            val callback = callback ?: return
            runOnMainDispatcher {
                if (serviceCallback !== source || this@HubConnection.callback !== callback ||
                    eventAt <= lastStateEventAt) return@runOnMainDispatcher
                lastStateEventAt = eventAt
                ProcessRuntimeState.serviceState = s
                callback.stateChangedWithSession(s, profileName, msg, sessionId)
            }
        }

        override fun cbSpeedUpdate(stats: SpeedDisplayData) {
            val source = this
            val callback = callback ?: return
            runOnMainDispatcher {
                if (serviceCallback !== source || this@HubConnection.callback !== callback) return@runOnMainDispatcher
                callback.cbSpeedUpdate(stats)
            }
        }

        override fun cbTrafficUpdate(stats: TrafficData) {
            val source = this
            val callback = callback ?: return
            runOnMainDispatcher {
                if (serviceCallback !== source || this@HubConnection.callback !== callback) return@runOnMainDispatcher
                callback.cbTrafficUpdate(stats)
            }
        }

        override fun cbSelectorUpdate(id: Long) {
            val source = this
            val callback = callback ?: return
            runOnMainDispatcher {
                if (serviceCallback !== source || this@HubConnection.callback !== callback) return@runOnMainDispatcher
                callback.cbSelectorUpdate(id)
            }
        }

        override fun serviceControlChanged(snapshot: LongArray) {
            val source = this
            val target = callback ?: return
            val at = snapshot.getOrNull(2) ?: return
            runOnMainDispatcher {
                if (serviceCallback !== source || callback !== target || at <= lastControlEventAt)
                    return@runOnMainDispatcher
                lastControlEventAt = at
                target.cbServiceControlChanged(snapshot)
            }
        }

        override fun missingPlugin(profileName: String, pluginName: String) {
            val source = this
            val callback = callback ?: return
            runOnMainDispatcher {
                if (serviceCallback !== source || this@HubConnection.callback !== callback) return@runOnMainDispatcher
                callback.missingPlugin(profileName, pluginName)
            }
        }

    }

    private var binder: IBinder? = null

    var service: IHubService? = null

    fun updateConnectionId(id: Int) {
        connectionId = id
        try {
            serviceCallback?.let { service?.registerCallback(it, id) }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
        // Android can reconnect a binding after the old service process died.
        // Clean up the prior stub instead of crashing on a duplicate registration.
        unregisterCallback()
        if (listenForDeath) try { this.binder?.unlinkToDeath(this, 0) }
        catch (_: NoSuchElementException) {}
        this.binder = binder
        val service = IHubService.Stub.asInterface(binder)!!
        this.service = service
        lastStateEventAt = 0L
        lastControlEventAt = 0L
        val stub = newServiceCallback()
        serviceCallback = stub
        try {
            if (listenForDeath) binder.linkToDeath(this, 0)
            service.registerCallback(stub, connectionId)
            callbackRegistered = true
        } catch (e: RemoteException) {
            e.printStackTrace()
        }
        callback?.onServiceConnected(service)
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        unregisterCallback()
        callback?.onServiceDisconnected()
        service = null
        binder = null
    }

    override fun binderDied() {
        serviceCallback = null
        service = null
        callbackRegistered = false
        if (!restartingApp) {
            callback?.also { runOnMainDispatcher { it.onBinderDied() } }
        }
    }

    private fun unregisterCallback() {
        val service = service
        val stub = serviceCallback
        serviceCallback = null
        if (service != null && stub != null && callbackRegistered) try {
            service.unregisterCallback(stub)
        } catch (_: RemoteException) {
        }
        callbackRegistered = false
    }

    fun connect(context: Context, callback: Callback?) {
        if (connectionActive) return
        connectionActive = true
        check(this.callback == null)
        this.callback = callback
        val intent = Intent(context, serviceClass).setAction(Action.SERVICE)
        context.bindService(intent, this, Context.BIND_AUTO_CREATE)
    }

    fun disconnect(context: Context) {
        unregisterCallback()
        if (connectionActive) try {
            context.unbindService(this)
        } catch (_: IllegalArgumentException) {
        }   // ignore
        connectionActive = false
        if (listenForDeath) try {
            binder?.unlinkToDeath(this, 0)
        } catch (_: NoSuchElementException) {
        }
        binder = null
        service = null
        callback = null
    }
}
