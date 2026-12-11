package com.niefigger.hub.bg.root

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.RequiresApi
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.VpnDnsCacheNetwork
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Passive, session-owned ROOT observation. Android callbacks are only
 * invalidations: read the current default, not the callback's old Network.
 * No requestNetwork, DNS dependency, polling or transport mutation. */
internal object RootUnderlayObserver {
    @RequiresApi(23)
    private fun capture(connectivity: ConnectivityManager): RootUnderlayState? {
        val active = connectivity.activeNetwork
        if (active == null) {
            return if (connectivity.activeNetwork == null) RootUnderlayState.Absent else null
        }
        if (!VpnDnsCacheNetwork.accepts(connectivity.getNetworkCapabilities(active))) return null
        val name = connectivity.getLinkProperties(active)?.interfaceName
            ?.takeIf { it.isNotBlank() } ?: return null
        val handle = active.networkHandle
        if (handle <= 0 || connectivity.activeNetwork != active) return null
        return RootUnderlayState.Present(handle, name)
    }

    @android.annotation.TargetApi(24)
    private suspend fun observeApi24(onChange: suspend (RootUnderlayIdentity.Change) -> Unit) {
        val connectivity = NieFiggerHub.connectivity
        val updates = Channel<Unit>(Channel.CONFLATED)
        val identity = RootUnderlayIdentity()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { updates.trySend(Unit) }
            override fun onLost(network: Network) { updates.trySend(Unit) }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                updates.trySend(Unit)
            }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                updates.trySend(Unit)
            }
        }
        var registered = false
        try {
            currentCoroutineContext().ensureActive()
            connectivity.registerDefaultNetworkCallback(callback)
            registered = true
            updates.trySend(Unit)
            for (ignored in updates) {
                currentCoroutineContext().ensureActive()
                val state = try {
                    capture(connectivity)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    null
                }
                currentCoroutineContext().ensureActive()
                val change = identity.observe(state)
                if (change != null) onChange(change)
            }
        } finally {
            updates.close()
            if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
                .onFailure { Logs.w(it) }
        }
    }

    suspend fun observe(onChange: suspend (RootUnderlayIdentity.Change) -> Unit) {
        if (Build.VERSION.SDK_INT < 24) return
        try {
            observeApi24(onChange)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Observation is optional; an OEM callback failure must not stop ROOT.
            Logs.w("ROOT underlay observer unavailable: " + e.javaClass.simpleName)
        }
    }

    fun describe(state: RootUnderlayState?): String = when (state) {
        null -> "unknown"
        RootUnderlayState.Absent -> "absent"
        is RootUnderlayState.Present -> "${state.interfaceName} (handle=${state.handle})"
    }
}
