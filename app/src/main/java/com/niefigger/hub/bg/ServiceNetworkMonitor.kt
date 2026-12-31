package com.niefigger.hub.bg

import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.niefigger.hub.Key
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.bg.proto.isRawCoreConfig
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.net.DefaultNetworkListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Observe the upstream for the current service session; lifecycle ownership stays in BaseService. */
internal suspend fun BaseService.Interface.startNetworkObservation() {
    val owner = data.proxy ?: return
    val key = Any()
    data.networkListenerKey = key
    upstreamInterfaceName = null
    // ROOT uses its own native interface monitor; the app's embedded
    // libcore reset cannot reach the external process.
    val ordinaryVpn = this is VpnService
    val externalRoot = owner is com.niefigger.hub.bg.proto.RootProxyInstance
    var previous: Network? = null
    var previousDns: UpstreamDnsSnapshot? = null
    var previousValidated: Boolean? = null
    var lost = false
    // Keep a pending physical change through DNS-only callbacks that reschedule the debounce.
    var pendingPhysicalRefresh = false
    var refreshRevision = 0L
    val hd = ordinaryVpn && owner.profile.configBean?.let {
        com.niefigger.hub.fmt.config.ProtonWarpProfile.isHandshake(it)
    } == true
    val hd5 = ordinaryVpn && owner.profile.configBean?.let {
        com.niefigger.hub.fmt.config.MasqueHandshake.isProfile(it)
    } == true
    var underlay = if (hd || hd5) HandshakeUnderlay<Network>() else null
    if (this is VpnService) handshakeUnderlay = underlay
    var invalidated = false

    // Keep the VPN route installed. A different physical network cannot
    // inherit the verified session, including when normal auto-reset is off.
    fun invalidateHandshake() {
        if (!hd || invalidated) return
        invalidated = true
        underlay?.invalidate()
        data.networkReconnectJob = data.binder.launch {
            while (data.proxy === owner && data.networkListenerKey === key &&
                data.state == State.Connecting) delay(100)
            if (data.proxy !== owner || data.networkListenerKey !== key ||
                data.state != State.Connected || !owner.isBoxInitialized()) return@launch
            val embedded = owner.box as? com.niefigger.hub.bg.core.LibcoreBox ?: return@launch
            try {
                withContext(Dispatchers.IO) { embedded.refreshNetworkForAndroid("changed", "vpn", true) }
                Logs.w("Handshake Detour: physical network changed. Restart the VPN.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Logs.w("Handshake Detour: network refresh failed. Restart the VPN.")
            }
        }
    }

    // Keep the VPN installed. Only a fully observed physical link can
    // obtain a new socket owner. Never repin an HD3/HD4 generation.
    fun refreshMasque(network: Network?, name: String?) {
        if (!hd5 || data.state != State.Connected || this !is VpnService) return
        underlay?.invalidate()
        underlay = network?.let { candidate ->
            HandshakeUnderlay<Network>().apply {
                observe(candidate)
                pin({ null }) { it == candidate && it == NieFiggerHub.underlyingNetwork }
            }
        }
        handshakeUnderlay = underlay
        val generation = underlay
        data.networkReconnectJob?.cancel()
        data.networkReconnectJob = data.binder.launch {
            if (data.proxy !== owner || data.networkListenerKey !== key ||
                data.state != State.Connected || handshakeUnderlay !== generation || !owner.isBoxInitialized()) return@launch
            val embedded = owner.box as? com.niefigger.hub.bg.core.LibcoreBox ?: return@launch
            try {
                withContext(Dispatchers.IO) {
                    embedded.refreshNetworkForAndroid(network?.toString() ?: "lost", name ?: "vpn", true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (handshakeUnderlay === generation) generation?.invalidate()
                Logs.w("MASQUE Handshake Detour: network refresh failed")
            }
        }
    }

    // Called on Main before refresh, after native completion and before fallback.
    fun refreshStillCurrent(network: Network, revision: Long): Boolean =
        data.proxy === owner && data.networkListenerKey === key &&
            data.state == State.Connected && !lost && previous == network &&
            refreshRevision == revision

    fun invalidateDiskScope() {
        // Embedded VPN still uses an immutable app-captured scope.
        // ROOT native DNS cache validates network changes in the core;
        // do not rotate its manual-clear generation on handover.
        if (VpnNetworkRefreshPolicy.invalidateDiskScope(
                owner.profile.type == ProxyEntity.TYPE_CONFIG,
                { owner.profile.isRawCoreConfig() }, ordinaryVpn, { DataStore.dnsCacheStorage })) {
            DataStore.dnsCacheGeneration = java.util.UUID.randomUUID().toString()
        }
    }
    val main = Handler(Looper.getMainLooper())
    DefaultNetworkListener.start(key) { network ->
        val link = network?.let { NieFiggerHub.connectivity.getLinkProperties(it) }
        val dns = link?.let {
            UpstreamDnsSnapshot(
                it.dnsServers.mapNotNull { address -> address.hostAddress },
                it.isPrivateDnsActive,
                it.privateDnsServerName
            )
        }
        val capabilities = network?.let { NieFiggerHub.connectivity.getNetworkCapabilities(it) }
        val physical = VpnDnsCacheNetwork.accepts(capabilities)
        val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        main.post {
            if (data.networkListenerKey !== key || data.proxy !== owner || !data.state.canStop) return@post
            // A VPN, vanished network or incomplete link is not a
            // usable physical upstream. Preserve loss until restoration.
            val name = link?.interfaceName
            if (network == null || !physical || name.isNullOrBlank()) {
                previousValidated = null
                underlay?.observe(null)
                NieFiggerHub.underlyingNetwork = null
                if (NetworkTransitionPolicy.lossStarted(previous, lost)) {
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
                    if (hd5) {
                        if (underlay != null) refreshMasque(null, null)
                    } else if (hd) invalidateHandshake() else {
                        data.networkReconnectJob?.cancel()
                        data.networkReconnectJob = null
                    }
                }
                return@post
            }
            val matchesSession = underlay?.observe(network) != false
            NieFiggerHub.underlyingNetwork = network
            val oldName = upstreamInterfaceName
            val oldNetwork = previous
            val restored = lost
            val validationRegained = NetworkTransitionPolicy.validationRegained(
                oldNetwork, network, oldName, name, restored, previousValidated, validated)
            previousValidated = validated
            val dnsChanged = UpstreamDnsSnapshot.changed(previousDns, dns)
            previousDns = dns
            upstreamInterfaceName = name
            previous = network
            lost = false
            val physicalChanged = NetworkTransitionPolicy.physicalChanged(oldNetwork, network, oldName, name, restored)
            val managedModernDnsChanged = dnsChanged && !owner.profile.isRawCoreConfig()
            if (physicalChanged || managedModernDnsChanged) {
                refreshRevision++
                invalidateDiskScope()
            }
            if (ordinaryVpn && data.state == State.Connected && (oldNetwork == null || physicalChanged))
                (this as VpnService).updateUnderlyingNetwork()
            if (hd5) {
                if (physicalChanged || !matchesSession || underlay == null) refreshMasque(network, name)
                return@post
            }
            if (hd) {
                if (physicalChanged || !matchesSession) invalidateHandshake()
                return@post
            }
            if (externalRoot) {
                if (validationRegained) {
                    (owner as com.niefigger.hub.bg.proto.RootProxyInstance)
                        .onRecoveryPowerChanged(refill = true)
                }
                if (physicalChanged) {
                    Logs.i("ROOT upstream changed: $oldName -> $name, restored=$restored; native core owns socket recovery")
                }
                return@post
            }
            if (!ordinaryVpn) {
                if (oldName != null && oldName != name && DataStore.networkChangeResetConnections) {
                    Logs.d("Network changed: $oldName -> $name")
                    resetCoreConnections()
                }
                return@post
            }
            if (validationRegained && data.state == State.Connected && owner.isBoxInitialized()) {
                val embedded = owner.box as? com.niefigger.hub.bg.core.LibcoreBox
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
                if (refreshStillCurrent(network, revision) &&
                    DataStore.networkChangeResetConnections && DataStore.serviceMode == Key.MODE_VPN) {
                    // Raw configurations and external processes may have their own
                    // network lifecycle. Keep their proven full-restart path.
                    val embedded = if (owner.isBoxInitialized())
                        owner.box as? com.niefigger.hub.bg.core.LibcoreBox else null
                    // A persistent database has an immutable scope marker for
                    // its lifetime. Do not write answers from the new network
                    // under the old scope, even after clearing the DNS cache.
                    val persistentCacheRequested = VpnNetworkRefreshPolicy.persistentCacheRequested(
                        DataStore.dnsCacheStorage, { owner.profile.isRawCoreConfig() },
                        { owner.profile.type == ProxyEntity.TYPE_CONFIG })
                    val refreshInPlace = VpnNetworkRefreshPolicy.canRefreshInPlace(
                        DataStore.vpnInPlaceNetworkRefresh, persistentCacheRequested,
                        { owner.profile.isRawCoreConfig() },
                        { owner.config.externalIndex.all { it.chain.isEmpty() } })
                    if (refreshInPlace && embedded != null) {
                        try {
                            val physicalRefresh = pendingPhysicalRefresh
                            withContext(Dispatchers.IO) {
                                embedded.refreshNetworkForAndroid(network.toString(), name, physicalRefresh)
                            }
                            if (!refreshStillCurrent(network, revision)) return@launch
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
                    if (!refreshStillCurrent(network, revision) || !DataStore.networkChangeResetConnections ||
                        DataStore.serviceMode != Key.MODE_VPN) return@launch
                    data.networkReconnectJob = null
                    Logs.i("VPN reconnect: restarting active session on $name ($network)")
                    stopRunner(restart = true)
                }
            }
        }
    }
}
