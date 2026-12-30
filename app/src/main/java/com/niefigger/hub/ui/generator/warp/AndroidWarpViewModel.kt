package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.WarpDpiTransport
import com.niefigger.hub.generator.warp.AndroidWarpAccountStore
import com.niefigger.hub.generator.warp.AndroidMasqueAccountStore
import com.niefigger.hub.generator.warp.WarpApi
import com.niefigger.hub.generator.warp.androidMasqueCache
import com.niefigger.hub.generator.warp.androidMasqueNetwork
import com.niefigger.hub.bg.VpnDnsCacheNetwork
import android.app.Application
import com.niefigger.hub.ui.generator.common.GeneratorPreferenceStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.database.DataStore

internal class AndroidWarpViewModel(application: Application) : AndroidViewModel(application) {
    private val dpi = WarpDpiTransport(application)
    private val preferences = GeneratorPreferenceStore(application)
    val model = WarpViewModel(
        { name -> application.assets.open(name).bufferedReader().use { it.readText() } },
        viewModelScope,
        dpi::register,
        registerNetwork = { connection ->
            if (connection == WarpApi.Connection.LocalProxy) WarpApi.register(connection, DataStore.mixedPort)
            else WarpApi.register(connection)
        },
        warpProbe = com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity::probeStandalone,
        masqueProbe = com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity::probeMasque,
        accountStore = AndroidWarpAccountStore(application),
        masqueStore = AndroidMasqueAccountStore(application),
        strategyCache = androidMasqueCache(application),
        strategyNetwork = { androidMasqueNetwork(application) { VpnDnsCacheNetwork.physicalNetwork() } },
        registerMasqueNetwork = { connection ->
            if (connection == WarpApi.Connection.LocalProxy) WarpApi.registerMasque(connection, DataStore.mixedPort)
            else WarpApi.registerMasque(connection)
        },
        initialPreferences = preferences.read(),
        initialRememberWg = preferences.rememberAccount(false),
        initialRememberMasque = preferences.rememberAccount(true),
        saveRememberConsent = preferences::saveRememberAccount,
        diagnosticSink = { event, line -> com.niefigger.hub.util.logging.Logs.generator(
            com.niefigger.hub.util.logging.GeneratorLogPolicy.Source.WARP, event, line) }
    )
    override fun onCleared() {
        model.dispose()
        super.onCleared()
    }
}
