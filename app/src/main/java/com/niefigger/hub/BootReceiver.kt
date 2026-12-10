package com.niefigger.hub

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.niefigger.hub.bg.SubscriptionUpdater
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher

open class BootReceiver : BroadcastReceiver() {
    companion object {
        private val componentName by lazy { ComponentName(app, io.nekohasekai.sagernet.BootReceiver::class.java) }
        var enabled: Boolean
            get() = app.packageManager.getComponentEnabledSetting(componentName) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            set(value) = app.packageManager.setComponentEnabledSetting(
                componentName, if (value) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
            )
    }

    override fun onReceive(context: Context, intent: Intent) {
        runOnDefaultDispatcher {
            SubscriptionUpdater.reconfigureUpdater()
        }

        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val unlocked = Build.VERSION.SDK_INT < 24 || NieFiggerHub.user.isUserUnlocked
        val nativeRootBoot = com.niefigger.hub.bg.root.RootBoot.adoptionEnabled()
        if (nativeRootBoot) {
            // Native service.d is the only authority for starting the core.
            // The Android service may only attach to an existing session.
            if (unlocked && DataStore.selectedProxy > 0) {
                NieFiggerHub.requestRootBootAdoption(waitForBoot = intent.action == Intent.ACTION_BOOT_COMPLETED)
            }
            return
        }
        if (!DataStore.persistAcrossReboot) {
            enabled = false
            return
        }
        if (unlocked && DataStore.selectedProxy > 0) NieFiggerHub.startService()
    }
}
