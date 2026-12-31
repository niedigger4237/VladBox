package com.niefigger.hub

import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.bg.HandshakeSocket
import com.niefigger.hub.bg.failHandshakeSocketOwner
import com.niefigger.hub.bg.logHandshakeSocket
import android.content.Context
import android.net.wifi.WifiManager
import android.os.ParcelFileDescriptor
import android.net.NetworkCapabilities
import java.io.IOException
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.android.PackageCache
import libcore.BoxPlatformInterface
import libcore.HubPlatformInterface
import java.net.InetSocketAddress

class NativeInterface : BoxPlatformInterface, HubPlatformInterface {

    //  libbox interface

    override fun autoDetectInterfaceControl(fd: Int) {
        val vpn = ProcessRuntimeState.vpnService ?: return
        if (!vpn.protect(fd)) {
            Logs.w("VPN Socket Protect returned false for fd=$fd")
            throw IOException("VPN socket protection failed")
        }
    }

    // Called only for direct WG/AWG UDP listener sockets in the embedded core.
    // Duplicate the fd: ParcelFileDescriptor owns its copy, not the native socket.
    override fun bindAndroidWireGuardSocket(fd: Int) {
        val vpn = ProcessRuntimeState.vpnService ?: return
        val network = NieFiggerHub.underlyingNetwork
        if (network == null) {
            // Initial startup may precede the first physical network callback.
            if (!vpn.protect(fd)) throw IOException("WG socket protection failed")
            Logs.w("VPN WireGuard socket: physical network binding unavailable; protected only")
            return
        }
        val caps = NieFiggerHub.connectivity.getNetworkCapabilities(network)
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            throw IOException("WG socket cannot bind to a VPN network")
        }
        ParcelFileDescriptor.fromFd(fd).use { copy ->
            network.bindSocket(copy.fileDescriptor)
        }
        if (!vpn.protect(fd)) throw IOException("WG socket protection failed")
        if (NieFiggerHub.underlyingNetwork != network || ProcessRuntimeState.vpnService !== vpn) {
            throw IOException("WG socket network changed during bind")
        }
        Logs.i("VPN WireGuard socket: bound and protected on network=$network")
    }

    // Require both operations for *each* outer socket. No protected-only fallback.
    override fun bindHandshakeDetourSocket(fd: Int, expected: Long): Long {
        val vpn = ProcessRuntimeState.vpnService ?: failHandshakeSocketOwner()
        val session = vpn.handshakeUnderlay ?: failHandshakeSocketOwner()
        val network = session.network
        return HandshakeSocket.bind(fd, expected, network, NieFiggerHub.connectivity, {
            ProcessRuntimeState.vpnService === vpn && vpn.handshakeUnderlay === session &&
                network != null && session.network == network && NieFiggerHub.underlyingNetwork == network
        }, { vpn.protect(it) }, ::logHandshakeSocket)
    }

    override fun handshakeNetworkGeneration(): Long {
        val vpn = ProcessRuntimeState.vpnService ?: return 0L
        val session = vpn.handshakeUnderlay ?: return 0L
        val network = session.network ?: return 0L
        val caps = runCatching { NieFiggerHub.connectivity.getNetworkCapabilities(network) }
            .getOrNull() ?: return 0L
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            ProcessRuntimeState.vpnService !== vpn || vpn.handshakeUnderlay !== session) return 0L
        return session.generation(NieFiggerHub.underlyingNetwork)
    }

    override fun openTun(singTunOptionsJson: String, tunPlatformOptionsJson: String): Long {
        if (ProcessRuntimeState.vpnService == null) {
            throw Exception("no VpnService")
        }
        return ProcessRuntimeState.vpnService!!.startVpn(singTunOptionsJson, tunPlatformOptionsJson).toLong()
    }

    override fun findConnectionOwner(
        ipProto: Int, srcIp: String, srcPort: Int, destIp: String, destPort: Int
    ): Int {
        return NieFiggerHub.connectivity.getConnectionOwnerUid(
            ipProto, InetSocketAddress(srcIp, srcPort), InetSocketAddress(destIp, destPort)
        )
    }

    override fun packageNameByUid(uid: Int): String {
        PackageCache.awaitLoadSync()

        if (uid <= 1000L) {
            return "android"
        }

        val packageNames = PackageCache.uidMap[uid]
        if (!packageNames.isNullOrEmpty()) for (packageName in packageNames) {
            return packageName
        }

        error("unknown uid $uid")
    }

    override fun uidByPackageName(packageName: String): Int {
        PackageCache.awaitLoadSync()
        return PackageCache[packageName] ?: 0
    }

    // TODO: 'getter for connectionInfo: WifiInfo!' is deprecated
    override fun wifiState(): String {
        val wifiManager =
            app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val connectionInfo = wifiManager.connectionInfo
        return "${connectionInfo.ssid},${connectionInfo.bssid}"
    }

    // Hub platform interface

    override fun useOfficialAssets(): Boolean {
        return DataStore.rulesProvider == 0
    }

    override fun selector_OnProxySelected(selectorTag: String, tag: String) {
        // This native callback has no session identity and may be emitted by
        // a temporary/test core. Managed selection is confirmed synchronously
        // by BaseService only after selectOutbound succeeds.
        // Traffic accounting follows routed outbound tags, not active profile.
        // Never mutate service state or reset global connections here.
        Logs.d("Selector notification: $selectorTag -> $tag")
    }

}
