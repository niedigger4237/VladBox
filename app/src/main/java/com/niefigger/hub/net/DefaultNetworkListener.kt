package com.niefigger.hub.net

import android.annotation.TargetApi
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import com.niefigger.hub.util.coroutines.processCoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.net.UnknownHostException

object DefaultNetworkListener {
    private sealed class NetworkMessage {
        class Start(val key: Any, val listener: (Network?) -> Unit) : NetworkMessage() {
            val done = CompletableDeferred<Unit>()
        }
        class Get : NetworkMessage() {
            val response = CompletableDeferred<Network>()
        }

        class Stop(val key: Any) : NetworkMessage() {
            val done = CompletableDeferred<Unit>()
        }

        class Put(val source: Callback, val network: Network) : NetworkMessage()
        class Update(val source: Callback, val network: Network) : NetworkMessage()
        class Lost(val source: Callback, val network: Network) : NetworkMessage()
    }

    private val messages = Channel<NetworkMessage>(Channel.UNLIMITED)
    private var registeredCallback: Callback? = null

    private fun consumeMessages() {
        processCoroutineScope.launch(Dispatchers.Default) {
            val listeners = mutableMapOf<Any, (Network?) -> Unit>()
            var network: Network? = null
            val pendingRequests = arrayListOf<NetworkMessage.Get>()
            fun notify(listener: (Network?) -> Unit) {
                runCatching { listener(network) }.onFailure { Logs.w(it) }
            }
            fun failPending() {
                pendingRequests.forEach { it.response.completeExceptionally(UnknownHostException()) }
                pendingRequests.clear()
            }
            for (message in messages) {
                pendingRequests.removeAll { !it.response.isActive }
                when (message) {
                    is NetworkMessage.Start -> {
                        if (listeners.isEmpty()) register()
                        listeners[message.key] = message.listener
                        if (network != null) notify(message.listener)
                        message.done.complete(Unit)
                    }
                    is NetworkMessage.Get -> {
                        if (listeners.isEmpty()) {
                            message.response.completeExceptionally(IllegalStateException("Getting network without any listeners is not supported"))
                        } else if (fallback) {
                            try {
                                val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                    NieFiggerHub.connectivity.activeNetwork
                                } else null
                                if (current == null) throw UnknownHostException()
                                message.response.complete(current)
                            } catch (e: Exception) { message.response.completeExceptionally(e) }
                        } else {
                            val current = network
                            if (current == null && message.response.isActive) pendingRequests += message
                            else if (current != null) message.response.complete(current)
                        }
                    }
                    is NetworkMessage.Stop -> {
                        if (listeners.remove(message.key) != null && listeners.isEmpty()) {
                            network = null
                            unregister()
                            failPending()
                        }
                        message.done.complete(Unit)
                    }
                    is NetworkMessage.Put -> if (message.source === registeredCallback) {
                        network = message.network
                        pendingRequests.forEach { it.response.complete(message.network) }
                        pendingRequests.clear()
                        listeners.values.forEach(::notify)
                    }
                    is NetworkMessage.Update -> if (message.source === registeredCallback && network == message.network) {
                        listeners.values.forEach(::notify)
                    }
                    is NetworkMessage.Lost -> if (message.source === registeredCallback && network == message.network) {
                        network = null
                        listeners.values.forEach(::notify)
                    }
                }
            }
        }
    }

    suspend fun start(key: Any, listener: (Network?) -> Unit) {
        val message = NetworkMessage.Start(key, listener)
        messages.send(message)
        message.done.await()
    }

    suspend fun get(): Network {
        val message = NetworkMessage.Get()
        try {
            messages.send(message)
            return message.response.await()
        } finally { message.response.cancel() }
    }

    suspend fun stop(key: Any) {
        val message = NetworkMessage.Stop(key)
        messages.send(message)
        message.done.await()
    }

    // Platform callbacks never block the ConnectivityThread on the consumer.
    private class Callback : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            messages.trySend(NetworkMessage.Put(this, network))
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            messages.trySend(NetworkMessage.Update(this, network))
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            messages.trySend(NetworkMessage.Update(this, network))
        }

        override fun onLost(network: Network) {
            messages.trySend(NetworkMessage.Lost(this, network))
        }
    }

    private var fallback = false
    private val request = NetworkRequest.Builder().apply {
        addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        if (Build.VERSION.SDK_INT == 23) {  // workarounds for OEM bugs
            removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            removeCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }
    }.build()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Start after all registration fields have been initialized.
    init { consumeMessages() }

    /**
     * Unfortunately registerDefaultNetworkCallback is going to return VPN interface since Android P DP1:
     * https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately, we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    private fun register() {
        try {
            fallback = false
            val callback = Callback()
            registeredCallback = callback
            when (Build.VERSION.SDK_INT) {
                in 31..Int.MAX_VALUE -> @TargetApi(31) {
                    NieFiggerHub.connectivity.registerBestMatchingNetworkCallback(
                        request, callback, mainHandler
                    )
                }
                in 28 until 31 -> @TargetApi(28) {  // we want REQUEST here instead of LISTEN
                    NieFiggerHub.connectivity.requestNetwork(request, callback, mainHandler)
                }
                in 26 until 28 -> @TargetApi(26) {
                    NieFiggerHub.connectivity.registerDefaultNetworkCallback(callback, mainHandler)
                }
                in 24 until 26 -> @TargetApi(24) {
                    NieFiggerHub.connectivity.registerDefaultNetworkCallback(callback)
                }
                else -> {
                    NieFiggerHub.connectivity.requestNetwork(request, callback)
                    // known bug on API 23: https://stackoverflow.com/a/33509180/2245107
                }
            }
        } catch (e: Exception) {
            Logs.w(e)
            fallback = true
            unregister()
        }
    }

    private fun unregister() {
        val callback = registeredCallback ?: return
        registeredCallback = null
        runCatching { NieFiggerHub.connectivity.unregisterNetworkCallback(callback) }.onFailure { Logs.w(it) }
    }
}
