package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.WarpDpiTransport
import com.niefigger.hub.generator.warp.AndroidWarpAccountStore
import com.niefigger.hub.generator.warp.AndroidMasqueAccountStore
import com.niefigger.hub.generator.warp.WarpApi
import android.app.Application
import com.niefigger.hub.ui.generator.common.GeneratorPreferenceStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.database.DataStore

internal class AndroidWarpViewModel(application: Application) : AndroidViewModel(application) {
    private val dpi = WarpDpiTransport(application)
    val model = WarpViewModel(
        { name -> application.assets.open(name).bufferedReader().use { it.readText() } },
        viewModelScope,
        dpi::register,
        registerNetwork = { connection -> WarpApi.register(connection, DataStore.mixedPort) },
        accountStore = AndroidWarpAccountStore(application),
        masqueStore = AndroidMasqueAccountStore(application),
        registerMasqueNetwork = { connection -> WarpApi.registerMasque(connection, DataStore.mixedPort) },
        initialPreferences = GeneratorPreferenceStore(application).read()
    )
    override fun onCleared() {
        model.dispose()
        super.onCleared()
    }
}
