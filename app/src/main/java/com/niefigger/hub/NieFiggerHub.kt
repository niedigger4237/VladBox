package com.niefigger.hub

import com.niefigger.hub.util.diagnostics.CrashHandler
import com.niefigger.hub.util.android.PackageCache
import com.niefigger.hub.net.DefaultNetworkListener
import com.niefigger.hub.util.display.Theme
import com.niefigger.hub.bg.ProcessRuntimeState
import android.annotation.SuppressLint
import android.app.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.PowerManager
import android.os.StrictMode
import android.os.UserManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import go.Seq
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.bg.root.RootRuntimeLayout
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.android.isOss
import com.niefigger.hub.util.android.isPreview
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.ui.MainActivity
import com.niefigger.hub.ui.SwitchActivity
import com.niefigger.hub.ui.VpnRequestActivity
import kotlinx.coroutines.DEBUG_PROPERTY_NAME
import kotlinx.coroutines.DEBUG_PROPERTY_VALUE_ON
import libcore.Libcore
import com.niefigger.hub.NativeInterface
import com.niefigger.hub.net.LocalResolverImpl
import com.niefigger.hub.util.JavaUtil
import com.niefigger.hub.util.cleanWebview
import java.io.File
import androidx.work.Configuration as WorkConfiguration

class NieFiggerHub : Application(),
    WorkConfiguration.Provider {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)

        application = this
    }

    private val nativeInterface = NativeInterface()

    // Shared by the ordinary VPN, all ROOT modes, Assets UI and libcore.
    // Keep certificates and the web dashboard in their original directory.
    val externalAssets: File by lazy { RootRuntimeLayout.assets }

    /** Install bundled SRS once; never overwrite user-updated rule sets. */
    private fun installBundledDefaultRuleSets() {
        val prefix = "sing-box/rule-set"
        val files = assets.list(prefix)
            ?: throw java.io.IOException("Default rule-set assets are missing from APK")
        val required = listOf(
            "geosite-category-ads-all.srs", "geoip-ru.srs", "geoip-private.srs",
            "geosite-category-gov-ru.srs", "geosite-category-ru.srs",
            "geosite-ru-suffixes.srs", "geosite-yandex.srs", "geosite-mailru.srs",
            "geosite-vk.srs", "geosite-private.srs"
        )
        for (name in required) {
            if (getSharedPreferences("deleted_srs", MODE_PRIVATE).getBoolean(name, false)) continue
            check(name in files) { "Missing bundled Default rule set: $name" }
            val destination = File(externalAssets, name)
            if (!destination.isFile || destination.length() == 0L) {
                val temporary = File.createTempFile("bundled-srs-", ".tmp", externalAssets)
                try {
                    assets.open("$prefix/$name").use { input ->
                        temporary.outputStream().use { output ->
                            com.niefigger.hub.fmt.SrsTransfer.copy(input, output)
                        }
                    }
                    temporary.inputStream().buffered().use { input ->
                        check(com.niefigger.hub.fmt.SrsIntegrity.valid(input)) {
                            "Invalid bundled SRS: $name"
                        }
                    }
                    // Only newly installed bytes inherit bundled provenance.
                    val sourceName = name.removeSuffix(".srs") + ".source-url.txt"
                    val source = if (sourceName in files) assets.open("$prefix/$sourceName").bufferedReader().use {
                        it.readText().trim().let(com.niefigger.hub.fmt.SrsSourcePolicy::exact)
                    } else null
                    val checksum = assets.open("$prefix/checksums.txt").bufferedReader().use { reader ->
                        reader.lineSequence().mapNotNull { line ->
                            val fields = line.trim().split(Regex("\\s+"), limit = 2)
                            if (fields.size == 2 && fields[1] == name) fields[0] else null
                        }.toList().singleOrNull()
                    }
                    check(checksum == com.niefigger.hub.fmt.SrsMetadata.identity(temporary).sha256) {
                        "Bundled SRS checksum mismatch: $name"
                    }
                    val versionName = name.removeSuffix(".srs") + ".version.txt"
                    val label = if (versionName in files) assets.open("$prefix/$versionName").bufferedReader().use {
                        it.readText().trim()
                    } else "Bundled"
                    com.niefigger.hub.database.BackupAssets.install(temporary, name, source, label)
                } finally { temporary.delete() }
            }
        }
    }

    val process: String = JavaUtil.getProcessName()
    private val isMainProcess = process == BuildConfig.APPLICATION_ID
    val isBgProcess = process.endsWith(":bg")

    override fun onCreate() {
        super.onCreate()

        Thread.setDefaultUncaughtExceptionHandler(CrashHandler)

        var routingRecovered = true
        if (isMainProcess || isBgProcess) {
            check(RootRuntimeLayout.ensureAssets()) { "Cannot create private SRS directory" }
            routingRecovered = runCatching {
                com.niefigger.hub.database.RouteProfiles.recoverOnStartup()
            }.onFailure {
                com.niefigger.hub.util.logging.Logs.w("Routing profile recovery failed; managed config generation will retry", it)
            }.isSuccess
            // Retire stored Legacy engine selection, including upgrades from old builds.
            // Removing the boot-affecting key also invalidates any old ROOT boot inputs.
            for (key in listOf(Key.DNS_ENGINE_MODE, "domain_strategy_for_direct", "domain_strategy_for_remote")) {
                if (DataStore.configurationStore.getString(key) != null) {
                    DataStore.configurationStore.remove(key)
                }
            }
            if (isMainProcess) {
                // Resolve interrupted file/metadata commits before installing defaults.
                val recovered = runCatching {
                    com.niefigger.hub.database.BackupAssets.recoverOnStartup()
                }.onFailure {
                    Logs.w("SRS transaction recovery failed; retaining rollback journal", it)
                }.isSuccess
                if (recovered) com.niefigger.hub.database.BackupAssets.withLock {
                    installBundledDefaultRuleSets()
                }
            }
            // earlier builds defaulted the log level to "none" and the settings screen persisted it
            if (!DataStore.configurationStore.getBoolean("logLevelDefaultInfo", false)) {
                if (DataStore.logLevel == 0) DataStore.logLevel = 2
                DataStore.configurationStore.putBoolean("logLevelDefaultInfo", true)
            }
            Seq.setContext(this)
            Libcore.initCore(
                process,
                cacheDir.absolutePath + "/",
                filesDir.absolutePath + "/",
                externalAssets.absolutePath + "/",
                DataStore.logBufSize,
                DataStore.logLevel > 0,
                nativeInterface, nativeInterface, LocalResolverImpl
            )

            // fix multi process issue in Android 9+
            JavaUtil.handleWebviewDir(this)

            runOnDefaultDispatcher {
                PackageCache.register()
                cleanWebview()
            }
        }

        if (isMainProcess) {
            if (routingRecovered) {
                ProfileManager.installDefaultRouteTemplate()
                ProfileManager.migrateDefaultAnalysisDomains()
            }
            Theme.apply(this)
            Theme.applyNightTheme()
            runOnDefaultDispatcher {
                DefaultNetworkListener.start(this) { network ->
                    underlyingNetwork = network?.takeIf {
                        val caps = connectivity.getNetworkCapabilities(it)
                        caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
                    }
                }

                updateNotificationChannels()
            }
        }

        if (BuildConfig.DEBUG) {
            System.setProperty(DEBUG_PROPERTY_NAME, DEBUG_PROPERTY_VALUE_ON)
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build()
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateNotificationChannels()
    }

    override fun getWorkManagerConfiguration(): WorkConfiguration {
        return WorkConfiguration.Builder()
            .setDefaultProcessName("${BuildConfig.APPLICATION_ID}:bg")
            .setWorkerFactory(com.niefigger.hub.bg.SubscriptionWorkerFactory)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)

        Libcore.forceGc()
    }

    @SuppressLint("InlinedApi")
    companion object {

        lateinit var application: NieFiggerHub

        val isTv by lazy {
            uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        }

        val configureIntent: (Context) -> PendingIntent by lazy {
            {
                PendingIntent.getActivity(
                    it,
                    0,
                    Intent(
                        application, MainActivity::class.java
                    ).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
                )
            }
        }
        val activity by lazy { application.getSystemService<ActivityManager>()!! }
        val clipboard by lazy { application.getSystemService<ClipboardManager>()!! }
        val connectivity by lazy { application.getSystemService<ConnectivityManager>()!! }
        val notification by lazy { application.getSystemService<NotificationManager>()!! }
        val user by lazy { application.getSystemService<UserManager>()!! }
        val uiMode by lazy { application.getSystemService<UiModeManager>()!! }
        val power by lazy { application.getSystemService<PowerManager>()!! }

        fun getClipboardText(): String {
            return clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.text?.toString() ?: ""
        }

        fun trySetPrimaryClip(clip: String) = try {
            clipboard.setPrimaryClip(ClipData.newPlainText(null, clip))
            true
        } catch (e: RuntimeException) {
            Logs.w(e)
            false
        }

        fun updateNotificationChannels() {
            if (Build.VERSION.SDK_INT >= 26) @RequiresApi(26) {
                notification.createNotificationChannels(
                    listOf(
                        NotificationChannel(
                            "service-vpn",
                            application.getText(R.string.service_vpn),
                            if (Build.VERSION.SDK_INT >= 28) NotificationManager.IMPORTANCE_MIN
                            else NotificationManager.IMPORTANCE_LOW
                        ),   // #1355
                        NotificationChannel(
                            "service-proxy",
                            application.getText(R.string.service_proxy),
                            NotificationManager.IMPORTANCE_LOW
                        ), NotificationChannel(
                            "service-subscription",
                            application.getText(R.string.service_subscription),
                            NotificationManager.IMPORTANCE_DEFAULT
                        ), NotificationChannel(
                            "connection-test",
                            application.getText(R.string.connection_test),
                            NotificationManager.IMPORTANCE_DEFAULT
                        )
                    )
                )
            }
        }

        internal fun profileSwitchIntent(context: Context) = Intent(context, SwitchActivity::class.java)

        internal fun vpnPermissionIntent(context: Context) = Intent(context, VpnRequestActivity::class.java)

        fun startService() = ContextCompat.startForegroundService(
            application, Intent(application, HubConnection.serviceClass)
        )

        internal fun requestRootBootAdoption(waitForBoot: Boolean = false) {
            if (!com.niefigger.hub.bg.root.RootBoot.adoptionEnabled() ||
                ProcessRuntimeState.serviceState.started) return
            val intent = Intent(application, io.nekohasekai.sagernet.bg.RootService::class.java).apply {
                action = com.niefigger.hub.bg.RootService.ACTION_ADOPT_BOOT
                putExtra(com.niefigger.hub.bg.RootService.EXTRA_WAIT_FOR_BOOT, waitForBoot)
            }
            try {
                ContextCompat.startForegroundService(application, intent)
            } catch (e: Exception) {
                // A restricted background launch can be retried when the UI is visible.
                com.niefigger.hub.util.logging.Logs.w("ROOT boot adoption: Android service launch unavailable", e)
            }
        }

        internal fun requestRootRecoveryStop(pid: Int) {
            if (pid <= 0 || ProcessRuntimeState.serviceState.started ||
                ProcessRuntimeState.serviceState == com.niefigger.hub.bg.BaseService.State.Stopping) return
            val intent = Intent(application, io.nekohasekai.sagernet.bg.RootService::class.java).apply {
                action = com.niefigger.hub.bg.RootService.ACTION_RECOVER_STOP
                putExtra(com.niefigger.hub.bg.RootService.EXTRA_SUPERVISOR_PID, pid)
            }
            try {
                ContextCompat.startForegroundService(application, intent)
            } catch (e: Exception) {
                com.niefigger.hub.util.logging.Logs.w("ROOT recovery service launch unavailable", e)
                android.widget.Toast.makeText(application, R.string.root_cleanup_unconfirmed,
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }

        fun reloadService() =
            application.sendBroadcast(Intent(Action.RELOAD).setPackage(application.packageName))

        fun notifyRoutingChanged() =
            application.sendBroadcast(Intent(Action.ROUTING_CHANGED).setPackage(application.packageName))

        // Unlike a generic reload, a queued selection may never start a stopped service.
        fun requestProfileSelection() =
            application.sendBroadcast(Intent(Action.SELECT_PROFILE).setPackage(application.packageName))

        // Deliver committed configuration changes to the service process, even
        // when the subscription worker and UI run in different processes.
        fun notifySelectorChanged(groupIds: Collection<Long>, profileIds: Collection<Long> = emptyList(),
                                  subscriptionRefresh: Boolean = false) {
            if (groupIds.isEmpty() && profileIds.isEmpty()) return
            application.sendBroadcast(Intent(Action.SELECTOR_CHANGED).setPackage(application.packageName)
                .putExtra("groups", groupIds.distinct().toLongArray())
                .putExtra("profiles", profileIds.distinct().toLongArray())
                .putExtra("subscriptionRefresh", subscriptionRefresh))
        }

        fun stopService() =
            application.sendBroadcast(Intent(Action.CLOSE).setPackage(application.packageName))

        @Volatile
        var underlyingNetwork: Network? = null

        var appVersionNameForDisplay = {
            var n = BuildConfig.VERSION_NAME
            if (isPreview) {
                n += " " + BuildConfig.PRE_VERSION_NAME
            } else if (!isOss) {
                n += " ${BuildConfig.FLAVOR}"
            }
            if (BuildConfig.DEBUG) {
                n += " DEBUG"
            }
            n
        }()
    }

}
