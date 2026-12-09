package com.niefigger.hub.ui.connection

import android.content.Context
import android.content.Intent
import androidx.fragment.app.Fragment
import com.jakewharton.processphoenix.ProcessPhoenix
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.R
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.ui.MainActivity
import com.niefigger.hub.ui.feedback.snackbar
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import kotlinx.coroutines.delay

fun Fragment.needReload() {
    if (ProcessRuntimeState.serviceState.started) {
        snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
            NieFiggerHub.reloadService()
        }.show()
    }
}

fun Fragment.needRestart() {
    snackbar(R.string.need_restart).setAction(R.string.apply) {
        triggerFullRestart(requireContext())
    }.show()
}

fun triggerFullRestart(ctx: Context) {
    runOnDefaultDispatcher {
        NieFiggerHub.stopService()
        delay(500)
        HubConnection.restartingApp = true
        val connection = HubConnection(HubConnection.CONNECTION_ID_RESTART_BG)
        connection.connect(ctx, RestartCallback {
            ProcessPhoenix.triggerRebirth(ctx, Intent(ctx, MainActivity::class.java))
        })
    }
}

private class RestartCallback(val callback: () -> Unit) : HubConnection.Callback {
    override fun stateChanged(
        state: BaseService.State,
        profileName: String?,
        msg: String?
    ) {
    }

    override fun onServiceConnected(service: IHubService) {
        callback()
    }
}
