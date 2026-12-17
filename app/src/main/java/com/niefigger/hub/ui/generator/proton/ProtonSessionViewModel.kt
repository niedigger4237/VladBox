package com.niefigger.hub.ui.generator.proton

import android.app.Application
import android.os.SystemClock
import com.niefigger.hub.bg.VpnDnsCacheNetwork
import androidx.lifecycle.AndroidViewModel
import com.niefigger.hub.generator.proton.ProtonMasquePreparation
import com.niefigger.hub.generator.proton.ProtonAwgPreparation
import com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity
import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.generator.warp.WarpApi
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.ui.generator.common.GeneratorPreferenceStore

/** Activity-owned operation, independent of drawer destinations. */
internal class ProtonSessionViewModel(application: Application) : AndroidViewModel(application) {
    private val assets = application.assets
    private fun asset(name: String) = assets.open(name).bufferedReader().use { it.readText() }
    val presets = ProtonPresets(::asset)
    val state = ProtonScreenState(presets.defaults(),
        masqueSession = ProtonMasquePreparation.Session { route -> WarpApi.registerMasque(route, DataStore.mixedPort) },
        awgSession = ProtonAwgPreparation.Session(::asset, { route -> WarpApi.register(route, DataStore.mixedPort) }),
        chainProbe = { config -> ProtonNativeConnectivity.probe(config) },
        initialPreferences = GeneratorPreferenceStore(application).read(),
        networkScope = { VpnDnsCacheNetwork.capture() },
        monotonicMs = { SystemClock.elapsedRealtime() },
        diagnosticSink = { event, line -> com.niefigger.hub.util.logging.Logs.generator(
            com.niefigger.hub.util.logging.GeneratorLogPolicy.Source.PROTON, event, line) })
    override fun onCleared() {
        state.reset()
        super.onCleared()
    }
}
