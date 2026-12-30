package com.niefigger.hub.ui

import com.niefigger.hub.bg.ProcessRuntimeState
import androidx.compose.runtime.collectAsState

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.niefigger.hub.ui.navigation.HubBackPolicy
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
import kotlinx.coroutines.CancellationException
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
import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.ui.feedback.alert
import com.niefigger.hub.util.android.isPlay
import com.niefigger.hub.util.android.isPreview
import com.niefigger.hub.ui.navigation.launchCustomTab
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.fmt.importing.parseProxies
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.util.Util
import com.niefigger.hub.ui.navigation.MainNavigationPublication
import com.niefigger.hub.ui.navigation.MainNavigationPresentation
import com.niefigger.hub.ui.importing.MainImportInbox
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.subscription.resolve.SubscriptionImportClassifier
import com.niefigger.hub.ui.importing.MainImportResultPublication
import com.niefigger.hub.ui.importing.MainImportViewModel
import com.niefigger.hub.ui.connection.MainServicePublication
import com.niefigger.hub.ui.preferences.MainPreferencePublication
import com.niefigger.hub.ui.recovery.RootRecoveryPublication
import com.niefigger.hub.ui.dashboard.DashboardHistoryPublication
import com.niefigger.hub.ui.subscription.GroupInterfaceAdapter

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
    private val preferencePublication = MainPreferencePublication()
    private var reloadNotice: Snackbar? = null
    private val groupInterface by lazy { GroupInterfaceAdapter(this) }
    private val importInbox by lazy {
        androidx.lifecycle.ViewModelProvider(this)[MainImportViewModel::class.java].inbox
    }
    private var importOwner = Any()
    private var importResumed = false
    private val importResults = MainImportResultPublication()
    private var importJob: Job? = null
    private var importDialog: androidx.appcompat.app.AlertDialog? = null

    // Old tasks can contain historical Fragment and Parcelable class names.
    // Reject only incompatible transient UI state, never persistent data.
    private fun compatibleUiState(state: Bundle?): Bundle? = try {
        state?.takeIf { it.getInt("hub_ui_state_schema", 0) == 1 }
    } catch (e: RuntimeException) {
        com.niefigger.hub.util.logging.Logs.w(e)
        null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val restoredState = compatibleUiState(savedInstanceState)
        super.onCreate(restoredState)

        // Remove legacy restored settings siblings before creating the owned child.
        supportFragmentManager.findFragmentById(R.id.settings)?.let { old ->
            if (old is NativeSettingsFragment || old is SettingsPreferenceFragment) {
                supportFragmentManager.beginTransaction().remove(old).commitNowAllowingStateLoss()
            }
        }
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
        generatorLogReturn = restoredState?.getInt("hub_generator_log_origin", 0)
            ?.takeIf { it == R.id.nav_warp || it == R.id.nav_proton }
        if (!NieFiggerHub.isTv) {
            binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
            binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerOpened(drawerView: android.view.View) {
                    binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
                }
                override fun onDrawerClosed(drawerView: android.view.View) {
                    binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
                }
            })
        }

        val restoredFragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        if (restoredFragment == null) {
            displayFragmentWithId(R.id.nav_configuration)
        } else {
            publishNavigation(restoredFragment)
        }
        onBackPressedDispatcher.addCallback {
            val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder)
            val settings = displayed as? SettingsFragment
            val generatorOrigin = if (displayed is LogcatFragment) generatorLogReturn else settings?.generatorOrigin
            when (HubBackPolicy.resolve(
                drawerVisible = binding.drawerLayout.isDrawerVisible(GravityCompat.START),
                settingsNested = settings?.canNavigateBack == true,
                pending = navigationPublication.hasPending,
                hasGeneratorOrigin = generatorOrigin != null,
                configuration = displayed is ConfigurationFragment
            )) {
                HubBackPolicy.Action.CLOSE_DRAWER -> binding.drawerLayout.closeDrawers()
                HubBackPolicy.Action.WAIT_FOR_NAVIGATION -> Unit
                HubBackPolicy.Action.SETTINGS_HOME -> settings?.navigateBack()
                HubBackPolicy.Action.RETURN_TO_ORIGIN -> generatorOrigin?.let { displayFragmentWithId(it) }
                HubBackPolicy.Action.CONFIGURATION -> displayFragmentWithId(R.id.nav_configuration)
                HubBackPolicy.Action.SYSTEM -> moveTaskToBack(true)
            }
        }

        binding.stats.onPowerClick = {
            if (ProcessRuntimeState.serviceState.canStop) NieFiggerHub.stopService() else connect.launch(null)
        }
        binding.stats.setOnClickListener { if (ProcessRuntimeState.serviceState.connected) binding.stats.testConnection() }
        binding.stats.observeConnectionTests(this)

        setContentView(binding.root)
        changeState(BaseService.State.Idle)
        attachServiceConnection()
        DataStore.configurationStore.registerChangeListener(this)
        GroupManager.userInterface = groupInterface

        if (importInbox.admitInitial(restoredState?.getBoolean("hub_initial_import_handled", false) == true)) {
            intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data?.let(::enqueueIntentImport)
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
                .setTitle(getString(R.string.preview_build_title))
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("hub_ui_state_schema", 1)
        outState.putBoolean("hub_initial_import_handled", importInbox.initialHandled)
        super.onSaveInstanceState(outState)
        val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        outState.putInt("hub_drawer_selection", destinationId(displayed) ?: drawerSelection.value)
        generatorLogReturn?.let { outState.putInt("hub_generator_log_origin", it) }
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
        if (intent.getBooleanExtra("openSelectionSource", false)) {
            displayFragmentWithId(R.id.nav_configuration)
            return
        }
        intent.data?.let(::enqueueIntentImport)
    }

    private fun enqueueIntentImport(uri: Uri) {
        val kind = if (SubscriptionImportClassifier.isSubscriptionIntent(uri.toString(), uri.scheme, uri.host))
            MainImportInbox.Kind.SUBSCRIPTION else MainImportInbox.Kind.PROFILE
        enqueueImport(uri, kind)
    }

    private fun enqueueImport(uri: Uri, kind: MainImportInbox.Kind) {
        if (isFinishing || isDestroyed) return
        importInbox.offer(uri.toString(), kind)
        pumpImports()
    }

    fun urlTest(): Int {
        val service = connection.service
        if (!ProcessRuntimeState.serviceState.connected || service == null) error("not started")
        return service.urlTest()
    }

    suspend fun importSubscription(uri: Uri) = onMainDispatcher {
        enqueueImport(uri, MainImportInbox.Kind.SUBSCRIPTION)
    }

    suspend fun importProfile(uri: Uri) = onMainDispatcher {
        enqueueImport(uri, MainImportInbox.Kind.PROFILE)
    }

    private class PreparedImport(
        val title: Int,
        val message: String,
        val subscription: Boolean = false,
        val options: SubscriptionBean? = null,
        val count: Int? = null,
        val apply: suspend (com.niefigger.hub.database.SelectionOverride?) -> String?,
    )

    private suspend fun prepareImport(request: MainImportInbox.Request): PreparedImport? {
        val uri = Uri.parse(request.uri)
        if (request.kind == MainImportInbox.Kind.SUBSCRIPTION) {
            val source = SubscriptionResolver.prepareImport(request.uri)
            val url = source?.storedLink ?: uri.getQueryParameter("url")
            val group = if (!url.isNullOrBlank()) {
                ProxyGroup(type = GroupType.SUBSCRIPTION).also {
                    it.subscription = SubscriptionBean().apply { link = url }
                    it.name = if (source != null) source.name else uri.getQueryParameter("name")
                }
            } else {
                val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return null
                com.niefigger.hub.fmt.parseUniversalSubscription(data)
            }
            val name = source?.label ?: group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link
                ?: group.subscription?.token
            if (name.isNullOrBlank()) return null
            group.name = group.name.takeIf { !it.isNullOrBlank() }
                ?: ("Subscription #" + System.currentTimeMillis())
            val offerDeviceRetry = group.subscription?.let { sub ->
                !sub.link.orEmpty().startsWith("content://", ignoreCase = true) &&
                    sub.sendDeviceId != true
            } == true
            val message = getString(R.string.subscription_import_message, name) +
                (if (source?.experimental == true) "\n\n" + getString(R.string.happ_local_import_warning) else "") +
                (if (offerDeviceRetry) "\n\n" + getString(R.string.subscription_hwid_retry_notice) else "")
            return PreparedImport(R.string.subscription_import, message, subscription = true, options = group.subscription) {
                RawUpdater.importNew(group, allowDeviceRetry = offerDeviceRetry, selection = it,
                    review = providerReview(group.name.orEmpty(), true))
            }
        }
        if (uri.scheme == "sn" && uri.host == "bundle") {
            val bundle = com.niefigger.hub.fmt.PortableChainBundle.parse(uri.toString())
            val count = bundle.beans.size + bundle.chains.size
            return PreparedImport(R.string.profile_import,
                resources.getQuantityString(R.plurals.added, count, count), count = count) {
                ProfileManager.createImportedChains(DataStore.selectedGroupForImport(), bundle.beans, bundle.chains)
                null
            }
        }
        val profile = parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        return PreparedImport(R.string.profile_import,
            getString(R.string.profile_import_message, profile.displayName()), count = 1) {
            ProfileManager.createProfile(DataStore.selectedGroupForImport(), profile)
            null
        }
    }

    private fun canPresentImport(): Boolean =
        importResumed && canNavigate()

    private fun pumpImports() {
        if (!canPresentImport() || importDialog != null) return
        val owner = importOwner
        val request = importInbox.claim(owner) ?: return
        importResults.invalidate()
        importJob = lifecycleScope.launch {
            try {
                val prepared = withContext(Dispatchers.Default) { prepareImport(request) }
                if (!canPresentImport() || !importInbox.owns(owner, request)) return@launch
                if (prepared == null) {
                    importInbox.complete(owner, request)
                    pumpImports()
                } else {
                    if (prepared.subscription) displayFragmentWithId(R.id.nav_group)
                    var controls: SelectionImportControls? = null
                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(prepared.title)
                        .setMessage(if (prepared.options == null) prepared.message else null)
                        .apply {
                            prepared.options?.let { options ->
                                controls = SelectionImportControls(context, prepared.message, android.widget.CheckBox(context).apply {
                                    text = "Xray JSON"
                                    isChecked = options.responseFormat == SubscriptionBean.FORMAT_XRAY_JSON
                                    setOnCheckedChangeListener { _, checked ->
                                        options.responseFormat = if (checked) SubscriptionBean.FORMAT_XRAY_JSON
                                            else SubscriptionBean.FORMAT_AUTO
                                    }
                                })
                                setView(controls!!.view)
                            }
                        }
                        .setPositiveButton(R.string.yes) { _, _ ->
                            if (canPresentImport() && importInbox.complete(owner, request))
                                applyConfirmedImport(prepared, importResults.begin(), controls?.confirm())
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
                    showImportDialog(owner, request, dialog)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (canPresentImport() && importInbox.owns(owner, request)) {
                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                        .setMessage(e.readableMessage)
                        .setPositiveButton(android.R.string.ok, null)
                        .create()
                    showImportDialog(owner, request, dialog)
                }
            } finally {
                if (!canPresentImport() && importInbox.owns(owner, request)) importInbox.release(owner)
            }
        }
    }

    private fun showImportDialog(owner: Any, request: MainImportInbox.Request, dialog: androidx.appcompat.app.AlertDialog) {
        importDialog = dialog
        dialog.setOnDismissListener {
            if (importDialog === dialog) {
                importDialog = null
                if (importInbox.owns(owner, request)) {
                    if (canPresentImport()) importInbox.complete(owner, request)
                    else importInbox.release(owner)
                }
                pumpImports()
            }
        }
        dialog.show()
    }

    private fun applyConfirmedImport(prepared: PreparedImport, ticket: MainImportResultPublication.Ticket,
        selection: com.niefigger.hub.database.SelectionOverride?) {
        // Confirmed storage work keeps its existing non-Activity-scoped lifetime.
        runOnDefaultDispatcher {
            try {
                val outcome = prepared.apply(selection)
                val count = prepared.count
                onMainDispatcher {
                    val current = importResults.consume(ticket)
                    if (outcome != null && canPresentImport()) {
                        snackbar(outcome).setDuration(Snackbar.LENGTH_LONG).show()
                    }
                    if (count != null && canPresentImport()) {
                        // A newer destination or confirmation owns navigation now.
                        if (current && importDialog == null) displayFragmentWithId(R.id.nav_configuration)
                        snackbar(resources.getQuantityString(R.plurals.added, count, count)).show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMainDispatcher {
                    val current = importResults.consume(ticket)
                    if (canPresentImport()) {
                        if (current && importDialog == null) alert(e.readableMessage).show()
                        else snackbar(e.readableMessage).show()
                    }
                }
            }
        }
    }

    private fun releaseImports() {
        importResumed = false
        importResults.invalidate()
        importInbox.release(importOwner)
        importOwner = Any()
        importJob?.cancel()
        importJob = null
        val previous = importDialog
        importDialog = null
        previous?.dismiss()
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
        if (!navigationPublication.hasPending && destinationId(displayed) == id &&
            (displayed as? SettingsFragment)?.generatorOrigin == null) {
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
        refreshBottomBar(fragment)
    }

    private fun refreshBottomBar(fragment: ToolbarFragment) {
        val show = MainNavigationPresentation.showBottomBar(
            configuration = fragment is ConfigurationFragment,
            dashboard = fragment is DashboardFragment,
            preference = DataStore.showBottomBar,
        )
        binding.stats.allowShow = show
        if (show) binding.stats.performShow() else binding.stats.performHide()
    }

    private var generatorLogReturn: Int? = null

    internal val canReturnFromGeneratorLogs: Boolean get() = generatorLogReturn != null

    internal fun openGeneratorTools(@IdRes origin: Int) {
        if (!canNavigate() || navigationPublication.hasPending) return
        if (origin != R.id.nav_warp && origin != R.id.nav_proton) return
        val displayed = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        if (destinationId(displayed) == origin) navigate(SettingsFragment.forGenerator(origin))
    }

    internal fun openGeneratorLogs(@IdRes origin: Int) {
        if (origin != R.id.nav_warp && origin != R.id.nav_proton) return
        if (displayFragmentWithId(R.id.nav_logcat)) generatorLogReturn = origin
    }

    private fun navigate(fragment: ToolbarFragment): Boolean {
        val ticket = navigationPublication.begin(canNavigate()) ?: return false
        generatorLogReturn = null
        importResults.invalidate()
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
        if (state != BaseService.State.Stopped) cancelRootRecovery()
        if (!state.canStop) clearReloadNotice()

        val previousSession = trafficModel.state.value.trafficSessionId
        trafficModel.updateServiceState(state, sessionId)
        binding.stats.changeState(state)
        if (!state.connected) cancelDashboardHistory()
        else if (previousSession != sessionId && historyPublication.started)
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

    private val servicePublication = MainServicePublication()
    private var serviceConnectionClosed = false
    private var foregroundConnection = true
    var connection = HubConnection(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
        private set

    private fun ownsConnection(source: HubConnection): Boolean =
        !serviceConnectionClosed && !isDestroyed && servicePublication.owns(source)

    private fun attachServiceConnection() {
        val source = connection
        servicePublication.attach(source)
        preferencePublication.noteBinding(DataStore.serviceMode)
        source.connect(this, object : HubConnection.Callback {
            override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
                if (ownsConnection(source)) this@MainActivity.stateChanged(state, profileName, msg)
            }

            override fun stateChangedWithSession(state: BaseService.State, profileName: String?, msg: String?, sessionId: Long) {
                if (ownsConnection(source)) this@MainActivity.stateChangedWithSession(state, profileName, msg, sessionId)
            }

            override fun cbSpeedUpdate(stats: SpeedDisplayData) {
                if (ownsConnection(source)) this@MainActivity.cbSpeedUpdate(stats)
            }

            override fun cbTrafficUpdate(data: TrafficData) {
                if (ownsConnection(source)) this@MainActivity.cbTrafficUpdate(data)
            }

            override fun cbSelectorUpdate(id: Long) {
                if (ownsConnection(source)) this@MainActivity.cbSelectorUpdate(id)
            }

            override fun missingPlugin(profileName: String, pluginName: String) {
                if (ownsConnection(source)) this@MainActivity.missingPlugin(profileName, pluginName)
            }

            override fun onServiceConnected(service: IHubService) {
                if (ownsConnection(source)) this@MainActivity.onServiceConnected(service)
            }

            override fun onServiceDisconnected() {
                if (ownsConnection(source)) this@MainActivity.onServiceDisconnected()
            }

            override fun onBinderDied() {
                // A queued death notification must not replace an already reconnected service.
                if (ownsConnection(source) && source.service == null) this@MainActivity.onBinderDied()
            }
        })
    }

    private val trafficModel by lazy {
        androidx.lifecycle.ViewModelProvider(this)[com.niefigger.hub.ui.compose.ConnectionViewModel::class.java]
    }
    private val historyPublication = DashboardHistoryPublication()
    private var trafficRestoreJob: Job? = null

    private fun cancelDashboardHistory() {
        historyPublication.invalidate()
        trafficRestoreJob?.cancel()
        trafficRestoreJob = null
    }

    private fun restoreDashboardHistory() {
        cancelDashboardHistory()
        val source = connection
        if (!ownsConnection(source)) return
        val binder = source.service ?: return
        val state = trafficModel.state.value
        if (!state.serviceState.connected) return
        val sessionId = state.trafficSessionId
        val ticket = historyPublication.begin(source, binder, sessionId) ?: return
        trafficRestoreJob = lifecycleScope.launch {
            val packed = withContext(Dispatchers.IO) {
                try { binder.getDashboardTrafficHistory(sessionId) }
                catch (_: RemoteException) { null }
            } ?: return@launch
            val latestState = trafficModel.state.value
            if (ownsConnection(source) && historyPublication.consume(ticket, connection,
                    connection.service, latestState.trafficSessionId, latestState.serviceState.connected)) {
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
        val source = connection
        if (!ownsConnection(source) || source.service !== service) return
        val ticket = servicePublication.begin(source) ?: return
        cancelRootRecovery()
        cancelDashboardHistory()
        serviceSnapshotJob?.cancel()
        serviceSnapshotJob = lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                try { service.dashboardSessionState } catch (_: RemoteException) { null }
            } ?: return@launch
            val state = snapshot.getOrNull(0)?.toInt()?.let { BaseService.State.values().getOrNull(it) }
                ?: return@launch
            val sessionId = snapshot.getOrNull(1) ?: return@launch
            val at = snapshot.getOrNull(2) ?: return@launch
            if (!ownsConnection(source) || !servicePublication.accepts(source, ticket) ||
                source.service !== service) return@launch
            if (!source.noteStateSnapshot(service, at)) {
                // A newer live state won; use its current session for history restoration.
                restoreDashboardHistory()
                return@launch
            }
            val previousSession = trafficModel.state.value.trafficSessionId
            changeState(state, sessionId = sessionId)
            if (state.connected && previousSession == sessionId) restoreDashboardHistory()
            refreshSelectorSelection(DataStore.selectedProxy)
            if (state == BaseService.State.Stopped) checkDetachedRootSession()
        }
    }

    override fun onServiceDisconnected() {
        servicePublication.disconnected(connection)
        serviceSnapshotJob?.cancel()
        changeState(BaseService.State.Idle)
    }

    override fun onBinderDied() {
        if (serviceConnectionClosed || isDestroyed || isFinishing) return
        servicePublication.close()
        serviceSnapshotJob?.cancel()
        cancelDashboardHistory()
        val previous = connection
        previous.disconnect(this)
        connection = HubConnection(
            if (foregroundConnection) HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND
            else HubConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND,
            true,
        )
        changeState(BaseService.State.Idle)
        attachServiceConnection()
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
        if (store !== DataStore.configurationStore) return
        runOnUiThread {
            if (serviceConnectionClosed || isFinishing || isDestroyed) return@runOnUiThread
            when (key) {
                Key.SERVICE_MODE -> reconcileServiceMode()
                Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                    if (ProcessRuntimeState.serviceState.canStop) {
                        preferencePublication.requestReload()
                        showReloadNotice()
                    }
                }
                Key.ENABLE_CLASH_API -> refreshNavMenu(DataStore.enableClashAPI)
                Key.SHOW_BOTTOM_BAR -> refreshCurrentBottomBar()
            }
        }
    }

    private fun reconcileServiceMode() {
        if (preferencePublication.needsBinding(DataStore.serviceMode)) onBinderDied()
    }

    private fun refreshCurrentBottomBar() {
        if (!navigationPublication.hasPending) {
            (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment)
                ?.let(::refreshBottomBar)
        }
    }

    private fun dismissReloadNotice() {
        reloadNotice?.dismiss()
        reloadNotice = null
    }

    private fun clearReloadNotice() {
        preferencePublication.clearReload()
        dismissReloadNotice()
    }

    private fun showReloadNotice() {
        if (!ProcessRuntimeState.serviceState.canStop) {
            clearReloadNotice()
            return
        }
        val ticket = preferencePublication.takeReload() ?: return
        dismissReloadNotice()
        val source = connection
        val mode = DataStore.serviceMode
        reloadNotice = snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
            if (preferencePublication.consumeReload(ticket) && ownsConnection(source) &&
                !isFinishing && DataStore.serviceMode == mode && ProcessRuntimeState.serviceState.canStop) {
                NieFiggerHub.reloadService()
            }
        }.also { it.show() }
    }

    private val rootRecoveryPublication = RootRecoveryPublication()
    private var rootRecoveryJob: Job? = null
    private var rootRecoveryDialog: androidx.appcompat.app.AlertDialog? = null

    private fun rootRecoveryIdle(): Boolean =
        !isFinishing && !isDestroyed &&
            HubConnection.serviceClass == io.nekohasekai.sagernet.bg.RootService::class.java &&
            !ProcessRuntimeState.serviceState.started &&
            ProcessRuntimeState.serviceState != BaseService.State.Stopping

    private fun acceptsRootRecovery(ticket: RootRecoveryPublication.Ticket): Boolean =
        ownsConnection(connection) && rootRecoveryPublication.accepts(ticket, connection,
            connection.service, DataStore.selectedProxy, DataStore.serviceMode, rootRecoveryIdle())

    private fun cancelRootRecovery() {
        rootRecoveryPublication.invalidate()
        rootRecoveryJob?.cancel()
        rootRecoveryJob = null
        val previous = rootRecoveryDialog
        rootRecoveryDialog = null
        previous?.dismiss()
    }

    private fun checkDetachedRootSession() {
        if (!rootRecoveryPublication.resumed || !rootRecoveryIdle() || !ownsConnection(connection)) return
        val source = connection
        val binder = source.service ?: return
        val profileId = DataStore.selectedProxy
        val ticket = rootRecoveryPublication.begin(source, binder, profileId, DataStore.serviceMode) ?: return
        rootRecoveryJob = lifecycleScope.launch {
            var retain = false
            try {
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
                if (!acceptsRootRecovery(ticket)) return@launch
                if (result.second) {
                    NieFiggerHub.requestRootBootAdoption()
                } else {
                    var confirmed = false
                    val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(R.string.root_recovery_title)
                        .setMessage(R.string.root_recovery_message)
                        .setPositiveButton(R.string.stop) { _, _ ->
                            if (acceptsRootRecovery(ticket)) {
                                confirmed = true
                                confirmRootRecovery(ticket, binder, result.first)
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
                    rootRecoveryDialog = dialog
                    dialog.setOnDismissListener {
                        if (rootRecoveryDialog === dialog) {
                            rootRecoveryDialog = null
                            if (!confirmed) rootRecoveryPublication.finish(ticket)
                        }
                    }
                    dialog.show()
                    retain = true
                }
            } finally {
                if (!retain) rootRecoveryPublication.finish(ticket)
            }
        }
    }

    private fun confirmRootRecovery(ticket: RootRecoveryPublication.Ticket, binder: IHubService, pid: Int) {
        rootRecoveryJob = lifecycleScope.launch {
            try {
                val verified = withContext(Dispatchers.IO) {
                    runCatching { binder.state }.getOrNull() == BaseService.State.Stopped.ordinal &&
                        com.niefigger.hub.bg.root.RootDaemon.ownedSupervisorPid() == pid
                }
                if (!acceptsRootRecovery(ticket)) return@launch
                if (verified) NieFiggerHub.requestRootRecoveryStop(pid)
                else snackbar(R.string.root_cleanup_unconfirmed).show()
            } finally {
                rootRecoveryPublication.finish(ticket)
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        preferencePublication.resume()
        reconcileServiceMode()
        refreshNavMenu(DataStore.enableClashAPI)
        refreshCurrentBottomBar()
        showReloadNotice()
        GroupManager.userInterface = groupInterface
        groupInterface.resume()
        rootRecoveryPublication.resume()
        checkDetachedRootSession()
        importResumed = true
        pumpImports()
    }

    override fun onPause() {
        preferencePublication.pause()
        dismissReloadNotice()
        groupInterface.pause()
        rootRecoveryPublication.pause()
        cancelRootRecovery()
        releaseImports()
        super.onPause()
    }

    override fun onStart() {
        foregroundConnection = true
        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
        historyPublication.start()
        restoreDashboardHistory()
        // The Room-backed preference may have changed in the service process
        // while this activity was stopped; a local preference listener is insufficient.
        refreshSelectorSelection(DataStore.selectedProxy)
    }

    override fun onStop() {
        rootRecoveryPublication.pause()
        cancelRootRecovery()
        historyPublication.stop()
        cancelDashboardHistory()
        foregroundConnection = false
        connection.updateConnectionId(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    override fun onDestroy() {
        preferencePublication.close()
        dismissReloadNotice()
        groupInterface.close()
        if (GroupManager.userInterface === groupInterface) GroupManager.userInterface = null
        releaseImports()
        rootRecoveryPublication.pause()
        cancelRootRecovery()
        navigationPublication.close()
        serviceConnectionClosed = true
        DataStore.configurationStore.unregisterChangeListener(this)
        servicePublication.close()
        serviceSnapshotJob?.cancel()
        historyPublication.stop()
        cancelDashboardHistory()
        super.onDestroy()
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
