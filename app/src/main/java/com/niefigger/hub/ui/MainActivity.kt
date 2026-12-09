package com.niefigger.hub.ui

import com.niefigger.hub.bg.ProcessRuntimeState
import androidx.compose.runtime.collectAsState

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.view.KeyEvent
import android.view.MenuItem
import androidx.activity.addCallback
import androidx.annotation.IdRes
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.preference.PreferenceDataStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import com.niefigger.hub.BuildConfig
import com.niefigger.hub.GroupType
import com.niefigger.hub.Key
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.aidl.IHubService
import com.niefigger.hub.aidl.SpeedDisplayData
import com.niefigger.hub.aidl.TrafficData
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.GroupManager
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener
import com.niefigger.hub.databinding.LayoutMainBinding
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.PluginEntry
import com.niefigger.hub.group.GroupUpdater
import com.niefigger.hub.ktx.alert
import com.niefigger.hub.ktx.isPlay
import com.niefigger.hub.ktx.isPreview
import com.niefigger.hub.ktx.launchCustomTab
import com.niefigger.hub.ktx.onMainDispatcher
import com.niefigger.hub.ktx.parseProxies
import com.niefigger.hub.ktx.readableMessage
import com.niefigger.hub.ktx.runOnDefaultDispatcher
import com.niefigger.hub.utils.Util

class MainActivity : ThemedActivity(),
    HubConnection.Callback,
    OnPreferenceDataStoreChangeListener,
    NavigationView.OnNavigationItemSelectedListener {

    lateinit var binding: LayoutMainBinding
    lateinit var navigation: NavigationView
    private val drawerModel by lazy { androidx.lifecycle.ViewModelProvider(this)[com.niefigger.hub.ui.compose.DrawerViewModel::class.java] }
    val drawerSelection get() = drawerModel.selection
    val drawerTrafficVisible get() = drawerModel.trafficVisible
    private val navigationPublication = MainNavigationPublication()

    // Old tasks can contain historical Fragment and Parcelable class names.
    // Reject only incompatible transient UI state, never persistent data.
    private fun compatibleUiState(state: Bundle?): Bundle? = try {
        state?.takeIf { it.getInt("hub_ui_state_schema", 0) == 1 }
    } catch (e: RuntimeException) {
        com.niefigger.hub.ktx.Logs.w(e)
        null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val restoredState = compatibleUiState(savedInstanceState)
        super.onCreate(restoredState)

        binding = LayoutMainBinding.inflate(layoutInflater)
        if (!NieFiggerHub.isTv) {
            val params = binding.navView.layoutParams as androidx.drawerlayout.widget.DrawerLayout.LayoutParams
            binding.drawerLayout.removeView(binding.navView)
            binding.drawerLayout.removeView(binding.navViewBlack)
            com.niefigger.hub.ui.compose.installHubDrawer(this, params)
        } else {
        if (themeResId !in intArrayOf(
                R.style.Theme_NieFiggerHub_Black
            )
        ) {
            navigation = binding.navView
            binding.drawerLayout.removeView(binding.navViewBlack)
        } else {
            navigation = binding.navViewBlack
            binding.drawerLayout.removeView(binding.navView)
        }
        navigation.setNavigationItemSelectedListener(this)
        }
        drawerSelection.value = restoredState?.getInt("hub_drawer_selection", R.id.nav_configuration) ?: R.id.nav_configuration

        val restoredFragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        if (restoredFragment == null) {
            displayFragmentWithId(R.id.nav_configuration)
        } else {
            publishNavigation(restoredFragment)
        }
        onBackPressedDispatcher.addCallback {
            if (!navigationPublication.hasPending &&
                supportFragmentManager.findFragmentById(R.id.fragment_holder) is ConfigurationFragment) {
                moveTaskToBack(true)
            } else {
                displayFragmentWithId(R.id.nav_configuration)
            }
        }

        binding.stats.onPowerClick = {
            if (ProcessRuntimeState.serviceState.canStop) NieFiggerHub.stopService() else connect.launch(null)
        }
        binding.stats.setOnClickListener { if (ProcessRuntimeState.serviceState.connected) binding.stats.testConnection() }

        setContentView(binding.root)
        changeState(BaseService.State.Idle)
        connection.connect(this, this)
        DataStore.configurationStore.registerChangeListener(this)
        GroupManager.userInterface = GroupInterfaceAdapter(this)

        if (intent?.action == Intent.ACTION_VIEW) {
            onNewIntent(intent)
        }

        refreshNavMenu(DataStore.enableClashAPI)

        // sdk 33 notification
        if (Build.VERSION.SDK_INT >= 33) {
            val checkPermission =
                ContextCompat.checkSelfPermission(this@MainActivity, POST_NOTIFICATIONS)
            if (checkPermission != PackageManager.PERMISSION_GRANTED) {
                //动态申请
                ActivityCompat.requestPermissions(
                    this@MainActivity, arrayOf(POST_NOTIFICATIONS), 0
                )
            }
        }

        if (isPreview) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Preview Build")
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("hub_ui_state_schema", 1)
        super.onSaveInstanceState(outState)
        val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        outState.putInt("hub_drawer_selection", destinationId(displayed) ?: drawerSelection.value)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // The framework may deliver the original Bundle again after onStart.
        compatibleUiState(savedInstanceState)?.let { super.onRestoreInstanceState(it) }
        (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment)?.let(::publishNavigation)
    }

    fun refreshNavMenu(clashApi: Boolean) {
        drawerTrafficVisible.value = clashApi
        if (::navigation.isInitialized) {
            navigation.menu.findItem(R.id.nav_traffic)?.isVisible = clashApi
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        val uri = intent.data ?: return

        runOnDefaultDispatcher {
            if (uri.scheme == "sn" && uri.host == "subscription" || uri.scheme == "clash") {
                importSubscription(uri)
            } else {
                importProfile(uri)
            }
        }
    }

    fun urlTest(): Int {
        if (!ProcessRuntimeState.serviceState.connected || connection.service == null) {
            error("not started")
        }
        return connection.service!!.urlTest()
    }

    suspend fun importSubscription(uri: Uri) {
        val group: ProxyGroup

        val url = uri.getQueryParameter("url")
        if (!url.isNullOrBlank()) {
            group = ProxyGroup(type = GroupType.SUBSCRIPTION)
            val subscription = SubscriptionBean()
            group.subscription = subscription

            // cleartext format
            subscription.link = url
            group.name = uri.getQueryParameter("name")
        } else {
            val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return
            try {
                group = com.niefigger.hub.fmt.parseUniversalSubscription(data)
            } catch (e: Exception) {
                onMainDispatcher {
                    alert(e.readableMessage).show()
                }
                return
            }
        }

        val name = group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link
        ?: group.subscription?.token
        if (name.isNullOrBlank()) return

        group.name = group.name.takeIf { !it.isNullOrBlank() }
            ?: ("Subscription #" + System.currentTimeMillis())

        onMainDispatcher {

            displayFragmentWithId(R.id.nav_group)

            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)
                .setMessage(getString(R.string.subscription_import_message, name))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportSubscription(group)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()

        }

    }

    private suspend fun finishImportSubscription(subscription: ProxyGroup) {
        GroupManager.createGroup(subscription)
        GroupUpdater.startUpdate(subscription, true)
    }

    suspend fun importProfile(uri: Uri) {
        if (uri.scheme == "sn" && uri.host == "bundle") {
            val bundle = try {
                com.niefigger.hub.fmt.PortableChainBundle.parse(uri.toString())
            } catch (e: Exception) {
                onMainDispatcher { alert(e.readableMessage).show() }
                return
            }
            val count = bundle.beans.size + bundle.chains.size
            onMainDispatcher {
                MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                    .setMessage(resources.getQuantityString(R.plurals.added, count, count))
                    .setPositiveButton(R.string.yes) { _, _ ->
                        runOnDefaultDispatcher {
                            try {
                                ProfileManager.createImportedChains(DataStore.selectedGroupForImport(), bundle.beans, bundle.chains)
                                onMainDispatcher {
                                    displayFragmentWithId(R.id.nav_configuration)
                                    snackbar(resources.getQuantityString(R.plurals.added, count, count)).show()
                                }
                            } catch (e: Exception) {
                                onMainDispatcher { alert(e.readableMessage).show() }
                            }
                        }
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            return
        }
        val profile = try {
            parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }

        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, profile.displayName()))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportProfile(profile)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

    }

    private suspend fun finishImportProfile(profile: AbstractBean) {
        val targetId = DataStore.selectedGroupForImport()

        ProfileManager.createProfile(targetId, profile)

        onMainDispatcher {
            displayFragmentWithId(R.id.nav_configuration)

            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()
        }
    }

    override fun missingPlugin(profileName: String, pluginName: String) {
        val pluginEntity = PluginEntry.find(pluginName)

        // unknown exe or neko plugin
        if (pluginEntity == null) {
            snackbar(getString(R.string.plugin_unknown, pluginName)).show()
            return
        }

        // official exe

        MaterialAlertDialogBuilder(this).setTitle(R.string.missing_plugin)
            .setMessage(
                getString(
                    R.string.profile_requiring_plugin, profileName, pluginEntity.displayName
                )
            )
            .setPositiveButton(R.string.action_download) { _, _ ->
                showDownloadDialog(pluginEntity)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.action_learn_more) { _, _ ->
                launchCustomTab("https://matsuridayo.github.io/nb4a-plugin/")
            }
            .show()
    }

    private fun showDownloadDialog(pluginEntry: PluginEntry) {
        var index = 0
        var playIndex = -1
        var fdroidIndex = -1

        val items = mutableListOf<String>()
        if (pluginEntry.downloadSource.playStore) {
            items.add(getString(R.string.install_from_play_store))
            playIndex = index++
        }
        if (pluginEntry.downloadSource.fdroid) {
            items.add(getString(R.string.install_from_fdroid))
            fdroidIndex = index++
        }

        items.add(getString(R.string.download))
        val downloadIndex = index

        MaterialAlertDialogBuilder(this).setTitle(pluginEntry.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    playIndex -> launchCustomTab("https://play.google.com/store/apps/details?id=${pluginEntry.packageName}")
                    fdroidIndex -> launchCustomTab("https://f-droid.org/packages/${pluginEntry.packageName}/")
                    downloadIndex -> launchCustomTab(pluginEntry.downloadSource.downloadLink)
                }
            }
            .show()
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean = selectDrawerDestination(item.itemId)

    fun selectDrawerDestination(@IdRes id: Int): Boolean {
        if (!canNavigate()) return false
        val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        if (!navigationPublication.hasPending && destinationId(displayed) == id) {
            binding.drawerLayout.closeDrawers()
            return true
        }
        return displayFragmentWithId(id)
    }

    private fun canNavigate(): Boolean =
        android.os.Looper.myLooper() == android.os.Looper.getMainLooper() &&
            !isFinishing && !isDestroyed &&
            !supportFragmentManager.isStateSaved && !supportFragmentManager.isDestroyed

    private fun destinationId(fragment: ToolbarFragment?): Int? = when (fragment) {
        is ConfigurationFragment -> R.id.nav_configuration
        is GroupFragment -> R.id.nav_group
        is RouteFragment -> R.id.nav_route
        is SettingsFragment -> R.id.nav_settings
        is WebviewFragment -> R.id.nav_traffic
        is ToolsFragment -> R.id.nav_tools
        is WarpFragment -> R.id.nav_warp
        is ProtonFragment -> R.id.nav_proton
        is LogcatFragment -> R.id.nav_logcat
        is AboutFragment -> R.id.nav_about
        else -> null
    }

    private fun publishNavigation(fragment: ToolbarFragment) {
        destinationId(fragment)?.let { id ->
            drawerSelection.value = id
            if (::navigation.isInitialized) navigation.menu.findItem(id)?.isChecked = true
        }
        val show = MainNavigationPresentation.showBottomBar(
            configuration = fragment is ConfigurationFragment,
            dashboard = fragment is DashboardFragment,
            preference = DataStore.showBottomBar,
        )
        binding.stats.allowShow = show
        if (show) binding.stats.performShow() else binding.stats.performHide()
    }

    private fun navigate(fragment: ToolbarFragment): Boolean {
        val ticket = navigationPublication.begin(canNavigate()) ?: return false
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_holder, fragment)
            .runOnCommit {
                if (navigationPublication.complete(ticket,
                        supportFragmentManager.findFragmentById(R.id.fragment_holder) === fragment) &&
                    !isFinishing && !isDestroyed) {
                    publishNavigation(fragment)
                }
            }
            .commit()
        binding.drawerLayout.closeDrawers()
        return true
    }

    fun displayFragment(fragment: ToolbarFragment) {
        navigate(fragment)
    }

    fun openDashboard() {
        displayFragment(DashboardFragment())
    }

    fun displayFragmentWithId(@IdRes id: Int): Boolean {
        val fragment = when (id) {
            R.id.nav_configuration -> ConfigurationFragment()
            R.id.nav_group -> GroupFragment()
            R.id.nav_route -> RouteFragment()
            R.id.nav_settings -> SettingsFragment()
            R.id.nav_traffic -> WebviewFragment()
            R.id.nav_tools -> ToolsFragment()
            R.id.nav_warp -> WarpFragment()
            R.id.nav_proton -> ProtonFragment()
            R.id.nav_logcat -> LogcatFragment()
            R.id.nav_about -> AboutFragment()
            else -> return false
        }
        return navigate(fragment)
    }

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
        animate: Boolean = false,
        sessionId: Long = 0L,
    ) {
        ProcessRuntimeState.serviceState = state

        val previousSession = trafficModel.state.value.trafficSessionId
        trafficModel.updateServiceState(state, sessionId)
        binding.stats.changeState(state)
        if (!state.connected) trafficRestoreJob?.cancel()
        else if (previousSession != sessionId && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            restoreDashboardHistory()
        if (msg != null) {
            snackbar(getString(R.string.vpn_error, msg)).show()
            if (state == BaseService.State.Stopped) checkDetachedRootSession()
        }
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            if (binding.stats.isShown) {
                anchorView = binding.stats
            }
            // TODO
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        changeState(state, msg, true)
    }

    override fun stateChangedWithSession(state: BaseService.State, profileName: String?, msg: String?, sessionId: Long) {
        changeState(state, msg, true, sessionId)
    }

    val connection = HubConnection(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
    private val trafficModel by lazy {
        androidx.lifecycle.ViewModelProvider(this)[com.niefigger.hub.ui.compose.ConnectionViewModel::class.java]
    }
    private var trafficRestoreJob: Job? = null

    private fun restoreDashboardHistory() {
        trafficRestoreJob?.cancel()
        val binder = connection.service ?: return
        val sessionId = trafficModel.state.value.trafficSessionId
        if (sessionId == 0L) return
        trafficRestoreJob = lifecycleScope.launch {
            val packed = withContext(Dispatchers.IO) {
                try { binder.getDashboardTrafficHistory(sessionId) }
                catch (_: RemoteException) { null }
            } ?: return@launch
            if (connection.service === binder && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                trafficModel.restoreTrafficHistory(sessionId, packed)
                val current = trafficModel.state.value
                if (current.trafficSessionId == sessionId) {
                    val cutoff = android.os.SystemClock.elapsedRealtime() -
                        maxOf(3000L, DataStore.speedInterval.toLong() * 2)
                    val latest = current.trafficHistory.lastOrNull()
                    if (latest != null && latest.elapsedMs >= cutoff) {
                        binding.stats.updateSpeed(latest.tx, latest.rx, sessionId, latest.elapsedMs)
                    } else trafficModel.expireSpeed(sessionId, cutoff)
                }
            }
        }
    }

    private var serviceSnapshotJob: Job? = null

    override fun onServiceConnected(service: IHubService) {
        // A ROOT supervisor transition can occupy the service's Main dispatcher.
        // Never wait synchronously for its Binder snapshot on the UI thread.
        serviceSnapshotJob?.cancel()
        serviceSnapshotJob = lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                try { service.dashboardSessionState } catch (_: RemoteException) { null }
            } ?: return@launch
            val state = snapshot.getOrNull(0)?.toInt()?.let { BaseService.State.values().getOrNull(it) }
                ?: return@launch
            val sessionId = snapshot.getOrNull(1) ?: return@launch
            val at = snapshot.getOrNull(2) ?: return@launch
            if (!connection.noteStateSnapshot(service, at)) return@launch
            changeState(state, sessionId = sessionId)
            refreshSelectorSelection(DataStore.selectedProxy)
            if (state == BaseService.State.Stopped) checkDetachedRootSession()
        }
    }

    override fun onServiceDisconnected() {
        serviceSnapshotJob?.cancel()
        changeState(BaseService.State.Idle)
    }
    override fun onBinderDied() {
        serviceSnapshotJob?.cancel()
        changeState(BaseService.State.Idle)
        connection.disconnect(this)
        connection.connect(this, this)
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) snackbar(R.string.vpn_permission_denied).show()
    }

    // may NOT called when app is in background
    // ONLY do UI update here, write DB in bg process
    override fun cbSpeedUpdate(stats: SpeedDisplayData) {
        binding.stats.updateSpeed(stats.txRateProxy, stats.rxRateProxy, stats.sessionId, stats.sampledAtMs,
            rateValid = stats.rateValid)
    }

    override fun cbTrafficUpdate(data: TrafficData) {
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(data)
        }
    }

    private var lastDisplayedProfileId = DataStore.selectedProxy

    private fun refreshSelectorSelection(id: Long) {
        val old = lastDisplayedProfileId
        lastDisplayedProfileId = id
        binding.stats.post { binding.stats.refreshConnectionCountry() }
        // The service owns persisted selection. Never write a delayed callback back to it.
        runOnDefaultDispatcher {
            if (old != id && old > 0) ProfileManager.postUpdate(old, true)
            if (id > 0) ProfileManager.postUpdate(id, true)
        }
    }

    override fun cbSelectorUpdate(id: Long) {
        // A delayed callback must not replace a more recent selection on resume.
        if (DataStore.currentProfile == id && ProcessRuntimeState.serviceState.started)
            refreshSelectorSelection(DataStore.selectedProxy)
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        when (key) {
            Key.SERVICE_MODE -> onBinderDied()
            Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                if (ProcessRuntimeState.serviceState.canStop) {
                    snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                        NieFiggerHub.reloadService()
                    }.show()
                }
            }
        }
    }

    private var rootRecoveryJob: Job? = null
    private var rootRecoveryDialog: androidx.appcompat.app.AlertDialog? = null

    private fun checkDetachedRootSession() {
        if (HubConnection.serviceClass != io.nekohasekai.sagernet.bg.RootService::class.java ||
            ProcessRuntimeState.serviceState.started || ProcessRuntimeState.serviceState == BaseService.State.Stopping ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            rootRecoveryJob?.isActive == true || rootRecoveryDialog?.isShowing == true) return
        val binder = connection.service ?: return
        rootRecoveryJob = lifecycleScope.launch {
            val profileId = DataStore.selectedProxy
            val result = withContext(Dispatchers.IO) {
                if (runCatching { binder.state }.getOrNull() != BaseService.State.Stopped.ordinal)
                    return@withContext null
                if (!com.niefigger.hub.bg.root.RootRuntimeLayout.base.isDirectory)
                    return@withContext null
                val daemon = com.niefigger.hub.bg.root.RootDaemon
                val live = daemon.bootSession(profileId)
                if (live != null) live.pid to true
                else daemon.ownedSupervisorPid()?.let { it to false }
            } ?: return@launch
            if (connection.service !== binder ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                HubConnection.serviceClass != io.nekohasekai.sagernet.bg.RootService::class.java ||
                ProcessRuntimeState.serviceState.started || ProcessRuntimeState.serviceState == BaseService.State.Stopping ||
                DataStore.selectedProxy != profileId) return@launch
            if (result.second) {
                NieFiggerHub.requestRootBootAdoption()
            } else {
                rootRecoveryDialog = MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.root_recovery_title)
                    .setMessage(R.string.root_recovery_message)
                    .setPositiveButton(R.string.stop) { _, _ ->
                        NieFiggerHub.requestRootRecoveryStop(result.first)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        checkDetachedRootSession()
    }

    override fun onStart() {
        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
        restoreDashboardHistory()
        // The Room-backed preference may have changed in the service process
        // while this activity was stopped; a local preference listener is insufficient.
        refreshSelectorSelection(DataStore.selectedProxy)
    }

    override fun onStop() {
        rootRecoveryJob?.cancel()
        rootRecoveryDialog?.dismiss()
        rootRecoveryDialog = null
        trafficRestoreJob?.cancel()
        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    override fun onDestroy() {
        navigationPublication.close()
        serviceSnapshotJob?.cancel()
        super.onDestroy()
        GroupManager.userInterface = null
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (super.onKeyDown(keyCode, event)) return true
                binding.drawerLayout.open()
                if (::navigation.isInitialized) navigation.requestFocus()
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (binding.drawerLayout.isOpen) {
                    binding.drawerLayout.close()
                    return true
                }
            }
        }

        if (super.onKeyDown(keyCode, event)) return true
        if (binding.drawerLayout.isOpen) return false

        val fragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }

}
