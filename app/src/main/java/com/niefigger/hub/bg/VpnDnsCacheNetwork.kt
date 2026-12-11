package com.niefigger.hub.bg

import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.fmt.PersistentDnsPolicy

/** Capture an explicitly identified physical network; unknown identity means
 * no reusable disk cache. No network request, DNS lookup or background task. */
internal object VpnDnsCacheNetwork {
    fun accepts(caps: NetworkCapabilities?): Boolean =
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    /** A remembered network handle may have lost its capabilities before the
     * callback reaches the service. Verify it on every System DNS admission. */
    fun physicalNetwork(): Network? = runCatching {
        val connectivity = NieFiggerHub.connectivity
        val tracked = NieFiggerHub.underlyingNetwork
        if (tracked != null) {
            tracked.takeIf { accepts(connectivity.getNetworkCapabilities(it)) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            connectivity.activeNetwork?.takeIf { accepts(connectivity.getNetworkCapabilities(it)) }
        } else null
    }.getOrNull()

    fun capture(): PersistentDnsPolicy.NetworkScope? = runCatching {
        if (Build.VERSION.SDK_INT < 24) return@runCatching null
        val connectivity = NieFiggerHub.connectivity
        val network = physicalNetwork() ?: return@runCatching null
        val link = connectivity.getLinkProperties(network) ?: return@runCatching null
        val boot = Settings.Global.getInt(NieFiggerHub.application.contentResolver, "boot_count", -1)
        if (boot < 0) return@runCatching null
        PersistentDnsPolicy.NetworkScope(boot, network.networkHandle,
            link.interfaceName.orEmpty(), link.dnsServers.mapNotNull { it.hostAddress },
            Build.VERSION.SDK_INT >= 28 && link.isPrivateDnsActive,
            if (Build.VERSION.SDK_INT >= 28) link.privateDnsServerName else null)
    }.getOrNull()
}
