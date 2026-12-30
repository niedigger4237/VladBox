package com.niefigger.hub.bg.proto

import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.ServiceNotification
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.buildConfig
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

open class ProxyInstance(profile: ProxyEntity, var service: BaseService.Interface? = null) :
    BoxInstance(profile) {

    var notTmp = true

    var lastSelectorGroupId = -1L
    var displayProfileName = ServiceNotification.genTitle(profile)

    // for TrafficLooper
    var looper: TrafficLooper? = null
    private var trafficScope: CoroutineScope? = null

    override fun buildConfig() {
        if (notTmp) super.buildConfig() else config = buildConfig(profile, forSelectorCheck = true)
        lastSelectorGroupId = super.config.selectorGroupId
        // Config JSON and trafficMap contain credential-bearing beans.
        // Never dump either, including in debug builds.
        if (notTmp) Logs.d("Core configuration generated")
    }

    // only use this in temporary instance
    fun buildConfigTmp() {
        notTmp = false
        buildConfig()
    }

    override suspend fun init() {
        super.init()
        if (pluginConfigs.isNotEmpty()) Logs.d("External plugin configurations prepared: ${pluginConfigs.size}")
    }

    override suspend fun loadConfig() {
        // Only real, managed embedded VPN sessions own this optional database.
        // RootProxyInstance and TestInstance have independent loadConfig methods.
        if (!notTmp || service == null ||
            com.niefigger.hub.database.DataStore.serviceMode != com.niefigger.hub.Key.MODE_VPN ||
            profile.type == ProxyEntity.TYPE_CONFIG) {
            super.loadConfig()
            return
        }
        val data = com.niefigger.hub.database.DataStore
        val cache = com.niefigger.hub.fmt.PersistentDnsPolicy
        val scope = if (data.dnsCacheStorage == "persistent" &&
            config.selectorGroupId < 0 && config.externalIndex.all { it.chain.isEmpty() }) {
            runCatching {
                // The active routing profile can change after config generation.
                val routeId = requireNotNull(config.routingProfileId)
                com.niefigger.hub.database.BackupAssets.withCacheEpoch { epoch ->
                    cache.vpnScope(config.config, profile.id, routeId, "${data.dnsCacheGeneration}:srs:$epoch",
                        com.niefigger.hub.bg.VpnDnsCacheNetwork.capture(),
                        networkResetEnabled = data.networkChangeResetConnections)
                }
            }.getOrNull()
        } else null
        val directory = cache.directory()
        if (scope == null && !directory.exists()) {
            super.loadConfig()
            return
        }
        box = com.niefigger.hub.bg.core.LibcoreBox(
            libcore.Libcore.newManagedDnsCacheInstance(prepareChainRuntime(bundled = true),
                com.niefigger.hub.net.LocalResolverImpl, directory.absolutePath, scope.orEmpty())
        )
    }

    private fun prepareLaunch() {
        if (isBoxInitialized()) box.setAsMain()
        // Install the tracker before native startup, not concurrently with routing.
        if (isBoxInitialized() && looper == null) {
            service?.let { owner ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                trafficScope = scope
                looper = TrafficLooper(owner.data, scope).also { it.prepare(this) }
            }
        }
    }

    // A detour start can wait for two network paths. Keep service callbacks,
    // including loss of the physical network, runnable on Main throughout.
    internal suspend fun launchHandshake() {
        check(config.handshakeDetour)
        prepareLaunch()
        launchPlugins()
        withContext(Dispatchers.IO) { startCore() }
        looper?.start()
    }

    override fun launch() {
        prepareLaunch()
        super.launch() // start box
        looper?.start()
    }

    override fun close() {
        try {
            // Do not let a stats query race the native box shutdown.
            runBlocking { looper?.stop() }
        } finally {
            looper = null
            trafficScope?.cancel()
            trafficScope = null
            super.close()
        }
    }
}
