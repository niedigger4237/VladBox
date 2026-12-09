package com.niefigger.hub.bg

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ProxyInfo
import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.niefigger.hub.*
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.LOCALHOST
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.ktx.*
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.ui.VpnRequestActivity
import com.niefigger.hub.utils.Subnet
import android.net.VpnService as BaseVpnService

open class VpnService : BaseVpnService(),
    BaseService.Interface {

    companion object {

        const val PRIVATE_VLAN4_CLIENT = "172.19.0.1"
        const val PRIVATE_VLAN4_ROUTER = "172.19.0.2"
        const val FAKEDNS_VLAN4_CLIENT = "198.18.0.0"
        const val PRIVATE_VLAN6_CLIENT = "fdfe:dcba:9876::1"
        const val PRIVATE_VLAN6_ROUTER = "fdfe:dcba:9876::2"

    }

    var conn: ParcelFileDescriptor? = null
    private var tetherSession: Long? = null

    private var metered = false

    override var upstreamInterfaceName: String? = null

    override suspend fun startProcesses() {
        ProcessRuntimeState.vpnService = this
        super.startProcesses() // launch proxy instance
    }

    override var wakeLock: PowerManager.WakeLock? = null

    @SuppressLint("WakelockTimeout")
    override fun acquireWakeLock() {
        wakeLock = NieFiggerHub.power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sagernet:vpn")
            .apply { acquire() }
    }

    override suspend fun beforeStopProcesses() {
        val token = tetherSession ?: return
        Logs.i("VPN tether: restoring Android forwarding before closing TUN")
        if (!com.niefigger.hub.bg.root.TetherVpn.stopAndAwait(token)) {
            Logs.w("VPN tether: cleanup pending; worker will continue after TUN closes")
        }
    }

    @Suppress("EXPERIMENTAL_API_USAGE")
    override fun killProcesses() {
        tetherSession?.let { com.niefigger.hub.bg.root.TetherVpn.stop(it) }
        tetherSession = null
        try {
            conn?.close()
        } finally {
            conn = null
            super.killProcesses()
        }
    }

    override fun onBind(intent: Intent) = when (intent.action) {
        SERVICE_INTERFACE -> super<BaseVpnService>.onBind(intent)
        else -> super<BaseService.Interface>.onBind(intent)
    }

    override val data = BaseService.Data(this)
    override val tag = "SagerNetVpnService"
    override fun createNotification(profileName: String) =
        ServiceNotification(this, profileName, "service-vpn")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (DataStore.serviceMode == Key.MODE_VPN) {
            if (prepare(this) != null) {
                startActivity(
                    Intent(
                        this, VpnRequestActivity::class.java
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else return super<BaseService.Interface>.onStartCommand(intent, flags, startId)
        }
        stopRunner()
        return Service.START_NOT_STICKY
    }

    inner class NullConnectionException : NullPointerException(),
        BaseService.ExpectedException {
        override fun getLocalizedMessage() = getString(R.string.reboot_required)
    }

    fun startVpn(tunOptionsJson: String, tunPlatformOptionsJson: String): Int {
//        Logs.d(tunOptionsJson)
//        Logs.d(tunPlatformOptionsJson)
//        val tunOptions = JSONObject(tunOptionsJson)

        // address & route & MTU ...... use NB4A GUI config
        val builder = Builder().setConfigureIntent(NieFiggerHub.configureIntent(this))
            .setSession(getString(R.string.app_name))
            .setMtu(DataStore.mtu)

        // Use the exact immutable plan from the core config for this VPN session.
        val plan = data.proxy!!.config.tunAddressPlan ?: TunAddressPlan.legacy()
        val ipv6Enabled = plan.ipv6Enabled ?: (DataStore.ipv6Mode != IPv6Mode.DISABLE)
        Logs.i("VPN TUN address: ${plan.cidr4}, IPv6=${if (ipv6Enabled) plan.cidr6 else "disabled"}")
        builder.addAddress(plan.ipv4, plan.ipv4Prefix)
        if (ipv6Enabled) {
            builder.addAddress(plan.ipv6, plan.ipv6Prefix)
        }
        builder.addDnsServer(plan.dns4)

        // route
        if (DataStore.bypassLan) {
            resources.getStringArray(R.array.bypass_private_route).forEach {
                val subnet = Subnet.fromString(it)!!
                builder.addRoute(subnet.address.hostAddress!!, subnet.prefixSize)
            }
            builder.addRoute(plan.dns4, 32)
            builder.addRoute(FAKEDNS_VLAN4_CLIENT, 15)
            // https://issuetracker.google.com/issues/149636790
            if (ipv6Enabled) {
                builder.addRoute("2000::", 3)
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
            if (ipv6Enabled) {
                builder.addRoute("::", 0)
            }
        }

        updateUnderlyingNetwork(builder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(metered)

        // app route
        val packageName = packageName
        var bypass = DataStore.bypass
        // "Proxy" mode with nothing selected would let only this app into the VPN, so every routing rule
        // would silently stop working: treat an empty selection as "all apps"
        val hasSelection = DataStore.individual.split('\n').any { it.isNotBlank() && !it.matches(Regex("u\\d+:.*")) }
        val proxyApps = DataStore.proxyApps && (bypass || hasSelection)
        val workaroundSYSTEM = false /* DataStore.tunImplementation == TunImplementation.SYSTEM */
        val needBypassRootUid = workaroundSYSTEM || data.proxy!!.config.trafficMap.values.any {
            it[0].hysteriaBean?.protocol == HysteriaBean.PROTOCOL_FAKETCP
        }

        if (proxyApps || needBypassRootUid) {
            val individual = mutableSetOf<String>()
            val allApps by lazy {
                packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS).filter {
                    when (it.packageName) {
                        packageName -> false
                        "android" -> true
                        else -> it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true
                    }
                }.map {
                    it.packageName
                }
            }
            if (proxyApps) {
                individual.addAll(DataStore.individual.split('\n').filter { it.isNotBlank() && !it.matches(Regex("u\\d+:.*")) })
                if (bypass && needBypassRootUid) {
                    val individualNew = allApps.toMutableList()
                    individualNew.removeAll(individual)
                    individual.clear()
                    individual.addAll(individualNew)
                    bypass = false
                }
            } else {
                individual.addAll(allApps)
                bypass = false
            }

            val added = mutableListOf<String>()

            individual.apply {
                // Allow Matsuri itself using VPN.
                remove(packageName)
                if (!bypass) add(packageName)
            }.forEach {
                try {
                    if (bypass) {
                        builder.addDisallowedApplication(it)
                    } else {
                        builder.addAllowedApplication(it)
                    }
                    added.add(it)
                } catch (ex: PackageManager.NameNotFoundException) {
                    Logs.w(ex)
                }
            }

            if (bypass) {
                Logs.d("Add bypass: ${added.joinToString(", ")}")
            } else {
                Logs.d("Add allow: ${added.joinToString(", ")}")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DataStore.appendHttpProxy) {
            builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOCALHOST, DataStore.mixedPort))
        }

        metered = DataStore.meteredNetwork
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(metered)
        conn = builder.establish() ?: throw NullConnectionException()
        // hotspot / USB / Bluetooth tethering through the VPN (root)
        tetherSession = com.niefigger.hub.bg.root.TetherVpn.start(
            plan, ipv6Enabled && data.proxy!!.config.tunAddressPlan != null
        )

        return conn!!.fd
    }

    fun updateUnderlyingNetwork(builder: Builder? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            val network = NieFiggerHub.underlyingNetwork
            if (builder != null) {
                // Before discovery, leave the builder's default underlying-network policy intact.
                if (network != null) builder.setUnderlyingNetworks(arrayOf(network))
            } else {
                // An empty list explicitly means no underlying network, not the previously lost one.
                val networks = if (network == null) emptyArray<Network>() else arrayOf(network)
                if (!setUnderlyingNetworks(networks)) Logs.d("VPN reconnect: underlying network update not applied")
            }
        }
    }

    override fun onRevoke() = stopRunner()

    override fun onDestroy() {
        try { cleanupOnDestroy() } finally { super.onDestroy() }
    }
}