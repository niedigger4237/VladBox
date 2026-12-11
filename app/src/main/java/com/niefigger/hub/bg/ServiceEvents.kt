package com.niefigger.hub.bg

import com.niefigger.hub.R
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.widget.Toast
import com.niefigger.hub.Action
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.util.coroutines.runOnMainDispatcher
import com.niefigger.hub.util.Util
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Event dispatch retains the current Data owner and the existing Binder scope. */
internal fun BaseService.Data.dispatchServiceEvent(service: BaseService.Interface, ctx: Context, intent: Intent) {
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
        Action.SELECT_PROFILE -> applySelectedProfile(service)
        Action.SELECTOR_CHANGED -> handleSelectorConfigurationChange(
            service,
            intent.getLongArrayExtra("groups") ?: longArrayOf(),
            intent.getLongArrayExtra("profiles") ?: longArrayOf(),
            intent.getBooleanExtra("subscriptionRefresh", false)
        )
        // Action.SWITCH_WAKE_LOCK -> runOnDefaultDispatcher { service.switchWakeLock() }
        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val idle = NieFiggerHub.power.isDeviceIdleMode
                val owner = proxy
                val transitioned = lastDeviceIdle != idle
                lastDeviceIdle = idle
                if (transitioned && owner is com.niefigger.hub.bg.proto.RootProxyInstance) {
                    owner.onRecoveryPowerChanged(refill = !idle)
                }
                if (idle) {
                    if (owner?.isInitialized() == true) owner.box.sleep()
                } else {
                    if (owner?.isInitialized() == true) owner.box.wake()
                    if (DataStore.wakeResetConnections) {
                        resetCoreConnections()
                    }
                    // A real Doze exit refills only the current embedded
                    // WireGuard recovery episode. Do not gate on screen state.
                    if (transitioned && service is VpnService && owner?.isBoxInitialized() == true) {
                        val embedded = owner.box as? com.niefigger.hub.bg.core.LibcoreBox
                        if (embedded != null) binder.launch {
                            if (proxy !== owner || destroyed || state != State.Connected ||
                                NieFiggerHub.power.isDeviceIdleMode) return@launch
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
            resetCoreConnections()
            runOnMainDispatcher {
                Util.collapseStatusBar(ctx)
                Toast.makeText(ctx, ContextCompat.getString(ctx, R.string.reset_upstream_done), Toast.LENGTH_SHORT)
                    .show()
            }
        }

        else -> service.stopRunner()
    }
}

internal fun Context.registerServiceEvents(data: BaseService.Data) {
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
}

internal fun BaseService.Interface.unregisterServiceEvents() {
    if (data.closeReceiverRegistered) {
        data.closeReceiverRegistered = false
        try { (this as Context).unregisterReceiver(data.receiver) }
        catch (_: IllegalArgumentException) {}
    }
}
