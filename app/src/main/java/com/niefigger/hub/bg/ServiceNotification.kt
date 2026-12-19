package com.niefigger.hub.bg

import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.niefigger.hub.Action
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.aidl.SpeedDisplayData
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.display.getColorAttr
import com.niefigger.hub.util.coroutines.runOnMainDispatcher
import com.niefigger.hub.util.display.Theme
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * User can customize visibility of notification since Android 8.
 * The default visibility:
 *
 * Android 8.x: always visible due to system limitations
 * VPN:         always invisible because of VPN notification/icon
 * Other:       always visible
 *
 * See also: https://github.com/aosp-mirror/platform_frameworks_base/commit/070d142993403cc2c42eca808ff3fafcee220ac4
 */
class ServiceNotification(
    private val service: BaseService.Interface, title: String,
    channel: String, visible: Boolean = false,
) : BroadcastReceiver() {
    companion object {
        const val notificationId = 1
        val flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

        fun genTitle(ent: ProxyEntity): String {
            val gn = if (DataStore.showGroupInNotification)
                HubDatabase.groupDao.getById(ent.groupId)?.displayName() else null
            return if (gn == null) ent.displayName() else "[$gn] ${ent.displayName()}"
        }
    }

    @Volatile private var destroyed = false
    private val lifecycleLock = Any()
    @Volatile var listenPostSpeed = NieFiggerHub.power.isInteractive

    suspend fun postNotificationSpeedUpdate(stats: SpeedDisplayData) {
        useBuilder {
            // A delayed sample cannot replace Waiting or a new session.
            if (!listenPostSpeed || service.data.notification !== this ||
                service.data.state != BaseService.State.Connected ||
                stats.sessionId == 0L || service.data.selectorSessionId != stats.sessionId) return@useBuilder
            val total = (service as Context).getString(
                R.string.traffic,
                Formatter.formatFileSize(service, stats.txTotal),
                Formatter.formatFileSize(service, stats.rxTotal)
            )
            if (!stats.rateValid) {
                // Show the actual cumulative traffic while the fresh rate is
                // being measured; never present sleep-averaged or fake speed.
                it.setStyle(null)
                it.setContentText(total)
                it.setSubText(null)
                return@useBuilder
            } else if (showDirectSpeed) {
                val speedDetail = (service as Context).getString(
                    R.string.speed_detail, service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.txRateProxy)
                    ), service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.rxRateProxy)
                    ), service.getString(
                        R.string.speed,
                        Formatter.formatFileSize(service, stats.txRateDirect)
                    ), service.getString(
                        R.string.speed,
                        Formatter.formatFileSize(service, stats.rxRateDirect)
                    )
                )
                it.setStyle(NotificationCompat.BigTextStyle().bigText(speedDetail))
                it.setContentText(speedDetail)
            } else {
                val speedSimple = (service as Context).getString(
                    R.string.traffic, service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.txRateProxy)
                    ), service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.rxRateProxy)
                    )
                )
                it.setContentText(speedSimple)
            }
            it.setSubText(total)
        }
        update()
    }

    suspend fun postServiceControlWaiting(waiting: Boolean) {
        useBuilder {
            it.setStyle(null)
            it.setContentText((service as Context).getString(if (waiting) R.string.sc_waiting else R.string.vpn_connected))
            it.setSubText(null)
        }
        update()
    }

    suspend fun postNotificationTitle(newTitle: String) {
        useBuilder {
            it.setContentTitle(newTitle)
        }
        update()
    }

    suspend fun postNotificationWakeLockStatus(acquired: Boolean) {
        updateActions()
        useBuilder {
            it.priority =
                if (acquired) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW
        }
        update()
    }

    private val showDirectSpeed = DataStore.showDirectSpeed

    private val builder = NotificationCompat.Builder(service as Context, channel)
        .setWhen(0)
        .setTicker(ContextCompat.getString(service, R.string.forward_success))
        .setContentTitle(title)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setContentIntent(NieFiggerHub.configureIntent(service))
        .setSmallIcon(R.drawable.ic_service_active)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(if (visible) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_MIN)

    private val buildLock = Mutex()

    private suspend fun useBuilder(f: (NotificationCompat.Builder) -> Unit) {
        buildLock.withLock {
            synchronized(lifecycleLock) {
                if (!destroyed) f(builder)
            }
        }
    }

    init {
        service as Context

        Theme.apply(app)
        Theme.apply(service)
        builder.color = service.getColorAttr(R.attr.colorPrimary)

        service.registerReceiver(this, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })

        runOnMainDispatcher {
            updateActions()
            show()
        }
    }

    private suspend fun updateActions() {
        service as Context
        val localized = ContextCompat.getContextForLanguage(service)
        useBuilder {
            it.clearActions()

            val closeAction = NotificationCompat.Action.Builder(
                0, localized.getText(R.string.stop), PendingIntent.getBroadcast(
                    service, 0, Intent(Action.CLOSE).setPackage(service.packageName), flags
                )
            ).setShowsUserInterface(false).build()
            it.addAction(closeAction)

            val switchAction = NotificationCompat.Action.Builder(
                0, localized.getString(R.string.action_switch), PendingIntent.getActivity(
                    service, 0, NieFiggerHub.profileSwitchIntent(service), flags
                )
            ).setShowsUserInterface(false).build()
            it.addAction(switchAction)

            val resetUpstreamAction = NotificationCompat.Action.Builder(
                0, localized.getString(R.string.reset_connections),
                PendingIntent.getBroadcast(
                    service, 0, Intent(Action.RESET_UPSTREAM_CONNECTIONS), flags
                )
            ).setShowsUserInterface(false).build()
            it.addAction(resetUpstreamAction)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Track screen changes even while connecting or waiting for Service Control.
        if (!destroyed) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> listenPostSpeed = true
                Intent.ACTION_SCREEN_OFF -> listenPostSpeed = false
                else -> return
            }
            if (service.data.notification === this) {
                when (service) {
                    is RootService -> (service.data.proxy as? com.niefigger.hub.bg.proto.RootProxyInstance)
                        ?.onScreenInteractiveChanged(listenPostSpeed)
                    is VpnService -> service.data.proxy?.looper?.onScreenInteractiveChanged(listenPostSpeed)
                }
            }
        }
    }


    private suspend fun show() =
        useBuilder {
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    (service as Service).startForeground(
                        notificationId,
                        it.build(),
                        // Only Android's VpnService has platform VPN authorization.
                        // ROOT and local proxy sessions must work without it.
                        if (service is VpnService) FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                        else FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } else {
                    (service as Service).startForeground(notificationId, it.build())
                }
            } catch (e: Exception) {
                Logs.w("Foreground service promotion failed", e)
                Toast.makeText(
                    NieFiggerHub.application,
                    "startForeground: $e",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private suspend fun update() = useBuilder {
        val context = service as Service
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return@useBuilder
        try {
            NotificationManagerCompat.from(context).notify(notificationId, it.build())
        } catch (e: SecurityException) {
            // Permission may be revoked between the check and notify().
            Logs.w("Notification update denied", e)
        }
    }

    fun destroy() {
        synchronized(lifecycleLock) {
            if (destroyed) return
            destroyed = true
            listenPostSpeed = false
            try {
                ServiceCompat.stopForeground(service as Service, ServiceCompat.STOP_FOREGROUND_REMOVE)
            } finally {
                try {
                    NotificationManagerCompat.from(service as Service).cancel(notificationId)
                } finally {
                    try { (service as Context).unregisterReceiver(this) } catch (_: IllegalArgumentException) {}
                }
            }
        }
    }
}
