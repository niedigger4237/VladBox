package io.nekohasekai.sagernet.bg

import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.PersistentDnsPolicy

/** Capture an explicitly identified physical network; unknown identity means
 * no reusable disk cache. No network request, DNS lookup or background task. */
internal object VpnDnsCacheNetwork {
    fun capture(): PersistentDnsPolicy.NetworkScope? = runCatching {
        if (Build.VERSION.SDK_INT < 24) return@runCatching null
        val connectivity = SagerNet.connectivity
        val network = SagerNet.underlyingNetwork ?: connectivity.activeNetwork
            ?: return@runCatching null
        val caps = connectivity.getNetworkCapabilities(network) ?: return@runCatching null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@runCatching null
        val link = connectivity.getLinkProperties(network) ?: return@runCatching null
        val boot = Settings.Global.getInt(SagerNet.application.contentResolver, "boot_count", -1)
        if (boot < 0) return@runCatching null
        PersistentDnsPolicy.NetworkScope(boot, network.networkHandle,
            link.interfaceName.orEmpty(), link.dnsServers.mapNotNull { it.hostAddress },
            Build.VERSION.SDK_INT >= 28 && link.isPrivateDnsActive,
            if (Build.VERSION.SDK_INT >= 28) link.privateDnsServerName else null)
    }.getOrNull()
}
