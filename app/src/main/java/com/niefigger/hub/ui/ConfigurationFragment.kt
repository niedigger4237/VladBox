package com.niefigger.hub.ui

import com.niefigger.hub.ui.profile.list.SubscriptionProjection

import androidx.core.content.ContextCompat
import com.niefigger.hub.ui.qr.QrFailure
import com.niefigger.hub.ui.reorder.DragCommitQueue
import com.niefigger.hub.ui.reorder.DragOrderPolicy
import com.niefigger.hub.ui.profile.list.GroupPagerSelectionPolicy
import com.niefigger.hub.ui.profile.list.ProfileListPresentationPolicy
import com.niefigger.hub.ui.profile.testing.LegacyPingResults
import com.niefigger.hub.ui.profile.testing.UrlTestBatch
import com.niefigger.hub.ui.profile.testing.UrlTestOutcome
import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.util.android.parcelableCompat
import androidx.compose.runtime.collectAsState

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.net.toUri
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.size
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.preference.PreferenceDataStore
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.niefigger.hub.GroupOrder
import com.niefigger.hub.GroupType
import com.niefigger.hub.Key
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.aidl.TrafficData
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.proto.UrlTest
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.GroupManager
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.ProfileTestResultPersistence
import com.niefigger.hub.database.ProfileGroupListPersistence
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener
import com.niefigger.hub.databinding.LayoutProfileListBinding
import com.niefigger.hub.databinding.LayoutProgressListBinding
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.fmt.v2ray.XrayJsonExport
import com.niefigger.hub.fmt.toUniversalLink
import com.niefigger.hub.group.GroupUpdater
import com.niefigger.hub.ui.layout.FixedLinearLayoutManager
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.fmt.importing.SubscriptionFoundException
import com.niefigger.hub.ui.feedback.alert
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.display.dp2px
import com.niefigger.hub.util.display.getColorAttr
import com.niefigger.hub.util.display.getColour
import com.niefigger.hub.util.network.isIpAddress
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.util.coroutines.runOnLifecycleDispatcher
import com.niefigger.hub.util.coroutines.runOnMainDispatcher
import com.niefigger.hub.ui.layout.scrollTo
import com.niefigger.hub.ui.feedback.showAllowingStateLoss
import com.niefigger.hub.ui.feedback.snackbar
import com.niefigger.hub.ui.documents.startFilesForResult
import com.niefigger.hub.ui.feedback.tryToShow
import com.niefigger.hub.ui.profile.ChainSettingsActivity
import com.niefigger.hub.ui.profile.settingIntent
import com.niefigger.hub.ui.profile.HttpSettingsActivity
import com.niefigger.hub.ui.profile.HysteriaSettingsActivity
import com.niefigger.hub.ui.profile.MieruSettingsActivity
import com.niefigger.hub.ui.profile.NaiveSettingsActivity
import com.niefigger.hub.ui.profile.SSHSettingsActivity
import com.niefigger.hub.ui.profile.ShadowsocksSettingsActivity
import com.niefigger.hub.ui.profile.SocksSettingsActivity
import com.niefigger.hub.ui.profile.TrojanGoSettingsActivity
import com.niefigger.hub.ui.profile.TrojanSettingsActivity
import com.niefigger.hub.ui.profile.TuicSettingsActivity
import com.niefigger.hub.ui.profile.VMessSettingsActivity
import com.niefigger.hub.ui.profile.WireGuardSettingsActivity
import com.niefigger.hub.widget.QRCodeDialog
import com.niefigger.hub.ui.qr.ProfileQrPayload
import com.niefigger.hub.ui.feedback.UndoSnackbarManager
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.niefigger.hub.Protocols
import com.niefigger.hub.Protocols.getProtocolColor
import com.niefigger.hub.proxy.anytls.AnyTLSSettingsActivity
import com.niefigger.hub.proxy.config.ConfigSettingActivity
import com.niefigger.hub.proxy.shadowtls.ShadowTLSSettingsActivity
import com.niefigger.hub.ui.profile.testing.ConnectionTestNotification
import okhttp3.internal.closeQuietly
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

class ConfigurationFragment @JvmOverloads constructor(
    val select: Boolean = false, val selectedItem: ProxyEntity? = null, val titleRes: Int = 0
) : ToolbarFragment(if (select || NieFiggerHub.isTv) R.layout.layout_group_list else R.layout.layout_group_compose),
    PopupMenu.OnMenuItemClickListener,
    Toolbar.OnMenuItemClickListener,
    SearchView.OnQueryTextListener,
    OnPreferenceDataStoreChangeListener {

    interface SelectCallback {
        fun returnProfile(profileId: Long)
    }

    internal val urlTestPending = MutableStateFlow<Set<Long>>(emptySet())
    internal val urlTestRunning = MutableStateFlow(false)
    private var urlTestJob: Job? = null

    lateinit var adapter: GroupPagerAdapter
    private var tabLayout: TabLayout? = null
    lateinit var groupPager: ViewPager2

    val alwaysShowAddress by lazy { DataStore.alwaysShowAddress }

    fun getCurrentGroupFragment(): GroupFragment? {
        return try {
            childFragmentManager.findFragmentByTag("f" + DataStore.selectedGroup) as GroupFragment?
        } catch (e: Exception) {
            Logs.e(e)
            null
        }
    }

    val updateSelectedCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrolled(
            position: Int, positionOffset: Float, positionOffsetPixels: Int
        ) {
            if (adapter.groupList.size > position) {
                DataStore.selectedGroup = adapter.groupList[position].id
            }
        }
    }

    override fun onQueryTextChange(query: String): Boolean {
        getCurrentGroupFragment()?.adapter?.filter(query)
        return false
    }

    override fun onQueryTextSubmit(query: String): Boolean = false

    @SuppressLint("DetachAndAttachSameFragment")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState != null) {
            parentFragmentManager.beginTransaction()
                .setReorderingAllowed(false)
                .detach(this)
                .attach(this)
                .commit()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (!select && NieFiggerHub.isTv) {
            toolbar.inflateMenu(R.menu.add_profile_menu)
            toolbar.setOnMenuItemClickListener(this)
        } else if (select) {
            toolbar.setTitle(titleRes)
            toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
            toolbar.setNavigationOnClickListener {
                requireActivity().finish()
            }
        }

        if (select || NieFiggerHub.isTv) {
            val foreground = requireContext().getColorAttr(android.R.attr.textColorPrimary)
            toolbar.overflowIcon = toolbar.overflowIcon?.mutate()?.apply { setTint(foreground) }
            for (index in 0 until toolbar.menu.size()) {
                val item = toolbar.menu.getItem(index)
                item.icon = item.icon?.mutate()?.apply { setTint(foreground) }
            }
            val searchView = toolbar.findViewById<SearchView>(R.id.action_search)
            if (searchView != null) {
                searchView.setOnQueryTextListener(this)
                searchView.maxWidth = Int.MAX_VALUE

                searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) {
                        cancelSearch(searchView)
                    }
                }
            }

        }

        groupPager = view.findViewById(R.id.group_pager)
        tabLayout = view.findViewById(R.id.group_tab)
        adapter = GroupPagerAdapter()
        ProfileManager.addListener(adapter)
        GroupManager.addListener(adapter)

        groupPager.adapter = adapter
        groupPager.offscreenPageLimit = 2

        tabLayout?.let { legacyTabs ->
        TabLayoutMediator(legacyTabs, groupPager) { tab, position ->
            if (adapter.groupList.size > position) {
                tab.text = adapter.groupList[position].displayName()
            }
            tab.view.setOnLongClickListener { // clear toast
                true
            }
        }.attach()

        toolbar.setOnClickListener { scrollToSelectedProfile() }
        }

        if (!select && !NieFiggerHub.isTv) {
            com.niefigger.hub.ui.compose.installProfileHeader(this, view)
        }
        DataStore.profileCacheStore.registerChangeListener(this)
    }

    fun scrollToSelectedProfile() {
        val fragment = getCurrentGroupFragment()

        if (fragment != null) {
            val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
            val selectedProfileIndex =
                fragment.adapter!!.configurationIdList.indexOf(selectedProxy)
            if (selectedProfileIndex != -1) {
                val layoutManager = fragment.layoutManager
                val first = layoutManager.findFirstVisibleItemPosition()
                val last = layoutManager.findLastVisibleItemPosition()

                if (selectedProfileIndex !in first..last) {
                    fragment.configurationListView.scrollTo(selectedProfileIndex, true)
                    return
                }

            }

            fragment.configurationListView.scrollTo(0)
        }

    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnMainDispatcher {
            // editingGroup
            if (key == Key.PROFILE_GROUP) {
                val targetId = DataStore.editingGroup
                if (targetId > 0 && targetId != DataStore.selectedGroup) {
                    DataStore.selectedGroup = targetId
                    val targetIndex = adapter.groupList.indexOfFirst { it.id == targetId }
                    if (targetIndex >= 0) {
                        groupPager.setCurrentItem(targetIndex, false)
                    } else {
                        adapter.reload()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        DataStore.profileCacheStore.unregisterChangeListener(this)

        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }

        super.onDestroy()
    }

    override fun onKeyDown(ketCode: Int, event: KeyEvent): Boolean {
        val fragment = getCurrentGroupFragment()
        fragment?.configurationListView?.apply {
            if (!hasFocus()) requestFocus()
        }
        return super.onKeyDown(ketCode, event)
    }

    // Imports may finish after navigation or Activity recreation. Never call
    // requireActivity/requireContext from their asynchronous result handlers.
    private fun showImportMessage(message: CharSequence) {
        val host = activity as? MainActivity
        if (isAdded && view != null && host != null && !host.isFinishing && !host.isDestroyed) {
            host.snackbar(message).show()
        } else {
            android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private val importFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
            if (file != null) {
                // Capture a resolver while the picker result is delivered.
                val resolver = app.contentResolver
                runOnDefaultDispatcher {
                    try {
                        val fileName = resolver.query(file, null, null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (column >= 0) cursor.getString(column) else null
                            } else null
                        }
                        val review = requireActivity().providerReview(fileName.orEmpty(), false)
                        val proxies = mutableListOf<AbstractBean>()
                        var xrayProfiles = false
                        val xrayChains = mutableListOf<XrayJsonImport.ImportedChain>()
                        if (fileName?.endsWith(".zip", ignoreCase = true) == true) {
                            ZipInputStream(requireNotNull(resolver.openInputStream(file))).use { zip ->
                                com.niefigger.hub.fmt.importing.ProfileZip.read(zip) { name, fileText ->
                                    val parsed = com.niefigger.hub.subscription.parse.SubscriptionFormatParser.parseRaw(fileText, name,
                                        { xrayChains.addAll(it) }, { xrayProfiles = true }, true, review = review)
                                    require(!parsed.isNullOrEmpty()) { getString(R.string.profile_invalid_definition) }
                                    proxies.addAll(parsed)
                                }
                            }
                        } else {
                            val fileText = requireNotNull(resolver.openInputStream(file)).use {
                                com.niefigger.hub.fmt.importing.ProfileFile.read(it)
                            }
                            com.niefigger.hub.subscription.parse.SubscriptionFormatParser.parseRaw(fileText, fileName ?: "",
                                { xrayChains.addAll(it) }, { xrayProfiles = true }, true, review = review)
                                ?.let { proxies.addAll(it) }
                        }
                        if (proxies.isEmpty()) onMainDispatcher {
                            showImportMessage(ContextCompat.getString(app, R.string.no_proxies_found_in_file))
                        } else import(proxies, xrayProfiles, xrayChains)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: SubscriptionFoundException) {
                        onMainDispatcher {
                            (activity as? MainActivity)?.takeUnless { it.isFinishing || it.isDestroyed }?.importSubscription(e.link.toUri())
                        }
                    } catch (e: Exception) {
                        Logs.w("Profile import failed")
                        onMainDispatcher {
                            showImportMessage(e.readableMessage)
                        }
                    }
                }
            }
        }

    suspend fun import(proxies: List<AbstractBean>, xrayProfiles: Boolean = false, xrayChains: List<XrayJsonImport.ImportedChain> = emptyList()) {
        val targetId = DataStore.selectedGroupForImport()
        if (xrayProfiles || xrayChains.isNotEmpty()) {
            ProfileManager.createImportedChains(targetId, proxies, xrayChains)
        } else {
            for (proxy in proxies) ProfileManager.createProfile(targetId, proxy)
        }
        onMainDispatcher {
            DataStore.editingGroup = targetId
            val count = proxies.size + xrayChains.size
            val localized = ContextCompat.getContextForLanguage(app)
            val added = localized.resources.getQuantityString(R.plurals.added, count, count)
            showImportMessage(if (xrayProfiles) "$added. ${localized.getString(R.string.xray_import_profiles_only)}" else added)
        }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean = onProfileAction(item.itemId)

    fun currentProfileOrder(): Int = getCurrentGroupFragment()?.proxyGroup?.order ?: GroupOrder.ORIGIN

    fun onProfileAction(actionId: Int): Boolean {
        when (actionId) {
            R.id.action_order_origin, R.id.action_order_by_name, R.id.action_order_by_delay -> {
                val group = getCurrentGroupFragment()?.proxyGroup ?: return true
                val order = when (actionId) {
                    R.id.action_order_by_name -> GroupOrder.BY_NAME
                    R.id.action_order_by_delay -> GroupOrder.BY_DELAY
                    else -> GroupOrder.ORIGIN
                }
                if (group.order != order) runOnDefaultDispatcher {
                    group.order = order
                    GroupManager.updateGroup(group)
                }
            }

            R.id.action_scan_qr_code -> {
                startActivity(Intent(context, ScannerActivity::class.java))
            }

            R.id.action_import_clipboard -> {
                val text = NieFiggerHub.getClipboardText()
                if (text.isBlank()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else runOnDefaultDispatcher {
                    try {
                        var xrayProfiles = false
                        val xrayChains = mutableListOf<XrayJsonImport.ImportedChain>()
                        val proxies = com.niefigger.hub.subscription.parse.SubscriptionFormatParser.parseRaw(text,
                            onXrayChains = { xrayChains.addAll(it) }, onXrayProfiles = { xrayProfiles = true },
                            allowAutoSelectDefinitions = true, review = requireActivity().providerReview("", false))
                        if (proxies.isNullOrEmpty()) onMainDispatcher {
                            showImportMessage(ContextCompat.getString(app, R.string.no_proxies_found_in_clipboard))
                        } else import(proxies, xrayProfiles, xrayChains)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: SubscriptionFoundException) {
                        onMainDispatcher {
                            (activity as? MainActivity)?.takeUnless { it.isFinishing || it.isDestroyed }?.importSubscription(e.link.toUri())
                        }
                    } catch (e: Exception) {
                        Logs.w("Profile import failed")
                        onMainDispatcher {
                            showImportMessage(e.readableMessage)
                        }
                    }
                }
            }

            R.id.action_import_file -> {
                startFilesForResult(importFile, "*/*")
            }

            R.id.action_new_socks -> {
                startActivity(Intent(requireActivity(), SocksSettingsActivity::class.java))
            }

            R.id.action_new_http -> {
                startActivity(Intent(requireActivity(), HttpSettingsActivity::class.java))
            }

            R.id.action_new_ss -> {
                startActivity(Intent(requireActivity(), ShadowsocksSettingsActivity::class.java))
            }

            R.id.action_new_vmess -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java))
            }

            R.id.action_new_vless -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java).apply {
                    putExtra("vless", true)
                })
            }

            R.id.action_new_trojan -> {
                startActivity(Intent(requireActivity(), TrojanSettingsActivity::class.java))
            }

            R.id.action_new_trojan_go -> {
                startActivity(Intent(requireActivity(), TrojanGoSettingsActivity::class.java))
            }

            R.id.action_new_mieru -> {
                startActivity(Intent(requireActivity(), MieruSettingsActivity::class.java))
            }

            R.id.action_new_naive -> {
                startActivity(Intent(requireActivity(), NaiveSettingsActivity::class.java))
            }

            R.id.action_new_hysteria -> {
                startActivity(Intent(requireActivity(), HysteriaSettingsActivity::class.java))
            }

            R.id.action_new_tuic -> {
                startActivity(Intent(requireActivity(), TuicSettingsActivity::class.java))
            }

            R.id.action_new_ssh -> {
                startActivity(Intent(requireActivity(), SSHSettingsActivity::class.java))
            }

            R.id.action_new_wg -> {
                startActivity(Intent(requireActivity(), WireGuardSettingsActivity::class.java))
            }

            R.id.action_new_shadowtls -> {
                startActivity(Intent(requireActivity(), ShadowTLSSettingsActivity::class.java))
            }

            R.id.action_new_anytls -> {
                startActivity(Intent(requireActivity(), AnyTLSSettingsActivity::class.java))
            }

            R.id.action_new_config -> {
                startActivity(Intent(requireActivity(), ConfigSettingActivity::class.java))
            }

            R.id.action_new_auto_select -> {
                startActivity(Intent(requireActivity(), com.niefigger.hub.ui.profile.AutoSelectDetailsActivity::class.java)
                    .putExtra("selectionEditor", true).putExtra("selectionSource", DataStore.currentGroupId()))
            }

            R.id.action_new_chain -> {
                startActivity(Intent(requireActivity(), ChainSettingsActivity::class.java))
            }

            R.id.action_update_subscription -> {
                val group = DataStore.currentGroup()
                if (group.type != GroupType.SUBSCRIPTION) {
                    snackbar(R.string.group_not_subscription).show()
                    Logs.e("onMenuItemClick: Group(${group.displayName()}) is not subscription")
                } else {
                    runOnLifecycleDispatcher {
                        GroupUpdater.startUpdate(group, true)
                    }
                }
            }

            R.id.action_clear_traffic_statistics -> {
                runOnDefaultDispatcher {
                    ProfileManager.clearStatistics(DataStore.currentGroupId(), traffic = true)
                }
            }

            R.id.action_connection_test_clear_results -> {
                if (ProcessRuntimeState.runningTest) return true
                runOnDefaultDispatcher {
                    ProfileManager.clearStatistics(DataStore.currentGroupId(), traffic = false)
                }
            }

            R.id.action_connection_test_delete_unavailable -> {
                if (ProcessRuntimeState.runningTest) return true
                runOnDefaultDispatcher {
                    val profiles = HubDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.status != 0 && profile.status != 1) {
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        onMainDispatcher {
                            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                                .setMessage(R.string.delete_confirm_prompt)
                                .setPositiveButton(R.string.yes) { _, _ ->
                                    runOnDefaultDispatcher {
                                        try {
                                            ProfileManager.deleteProfiles(toClear.map { it.id })
                                        } catch (e: Exception) {
                                            onMainDispatcher {
                                                if (isAdded) MaterialAlertDialogBuilder(requireContext())
                                                    .setMessage(e.message ?: getString(R.string.profile_delete_multiple_failed))
                                                    .setPositiveButton(android.R.string.ok, null).show()
                                            }
                                        }
                                    }
                                }
                                .setNegativeButton(R.string.no, null)
                                .show()
                        }
                    }
                }
            }

            R.id.action_remove_duplicate -> {
                runOnDefaultDispatcher {
                    val profiles = HubDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    val toClear = mutableListOf<ProxyEntity>()
                    val uniqueProxies = LinkedHashSet<Protocols.Deduplication>()
                    for (pf in profiles) {
                        if (pf.type == ProxyEntity.TYPE_USER_AUTO_SELECT) continue
                        val proxy = Protocols.Deduplication(pf.requireBean(), pf.displayType())
                        if (!uniqueProxies.add(proxy)) {
                            toClear += pf
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        onMainDispatcher {
                            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                                .setMessage(
                                    getString(R.string.delete_confirm_prompt) + "\n" +
                                            toClear.mapIndexedNotNull { index, proxyEntity ->
                                                if (index < 20) {
                                                    proxyEntity.displayName()
                                                } else if (index == 20) {
                                                    "......"
                                                } else {
                                                    null
                                                }
                                            }.joinToString("\n")
                                )
                                .setPositiveButton(R.string.yes) { _, _ ->
                                    runOnDefaultDispatcher {
                                        try {
                                            ProfileManager.deleteProfiles(toClear.map { it.id })
                                        } catch (e: Exception) {
                                            onMainDispatcher {
                                                if (isAdded) MaterialAlertDialogBuilder(requireContext())
                                                    .setMessage(e.message ?: getString(R.string.profile_delete_multiple_failed))
                                                    .setPositiveButton(android.R.string.ok, null).show()
                                            }
                                        }
                                    }
                                }
                                .setNegativeButton(R.string.no, null)
                                .show()
                        }
                    }
                }
            }

            R.id.action_connection_tcp_ping -> {
                pingTest(false)
            }

            R.id.action_connection_url_test -> {
                urlTest()
            }
        }
        return true
    }

    inner class TestDialog {
        val binding = LayoutProgressListBinding.inflate(layoutInflater)
        val builder = MaterialAlertDialogBuilder(requireContext()).setView(binding.root)
            .setPositiveButton(R.string.minimize) { _, _ ->
                minimize()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                cancel()
            }
            .setCancelable(false)

        lateinit var cancel: () -> Unit
        lateinit var minimize: () -> Unit

        val dialogStatus = AtomicInteger(0) // 1: hidden 2: cancelled
        var notification: ConnectionTestNotification? = null

        internal val results = LegacyPingResults()
        var proxyN = 0
        val finishedN = AtomicInteger(0)

        fun update(profile: ProxyEntity, testedBean: AbstractBean) {
            results.record(profile, testedBean)
            runOnMainDispatcher {
                val context = context ?: return@runOnMainDispatcher
                val progress = finishedN.addAndGet(1)
                val status = dialogStatus.get()
                notification?.updateNotification(
                    progress,
                    proxyN,
                    progress >= proxyN || status == 2
                )
                if (status >= 1) return@runOnMainDispatcher
                if (!isAdded) return@runOnMainDispatcher

                // refresh dialog

                var profileStatusText: String? = null
                var profileStatusColor = 0

                when (profile.status) {
                    -1 -> {
                        profileStatusText = profile.error
                        profileStatusColor = context.getColorAttr(android.R.attr.textColorSecondary)
                    }

                    0 -> {
                        profileStatusText = getString(R.string.connection_test_testing)
                        profileStatusColor = context.getColorAttr(android.R.attr.textColorSecondary)
                    }

                    1 -> {
                        profileStatusText = getString(R.string.available, profile.ping)
                        profileStatusColor = context.getColour(R.color.material_green_500)
                    }

                    2 -> {
                        profileStatusText = profile.error
                        profileStatusColor = context.getColour(R.color.material_red_500)
                    }

                    3 -> {
                        val err = profile.error ?: ""
                        val msg = Protocols.genFriendlyMsg(err)
                        profileStatusText = if (msg != err) msg else getString(R.string.unavailable)
                        profileStatusColor = context.getColour(R.color.material_red_500)
                    }
                }

                val text = SpannableStringBuilder().apply {
                    append("\n" + profile.displayName())
                    append("\n")
                    append(
                        profile.displayType(),
                        ForegroundColorSpan(context.getProtocolColor(profile.type)),
                        SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    append(" ")
                    append(
                        profileStatusText,
                        ForegroundColorSpan(profileStatusColor),
                        SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    append("\n")
                }

                binding.nowTesting.text = text
                binding.progress.text = "$progress / $proxyN"
            }
        }

    }

    @OptIn(DelicateCoroutinesApi::class)
    @Suppress("EXPERIMENTAL_API_USAGE")
    fun pingTest(icmpPing: Boolean) {
        if (ProcessRuntimeState.runningTest) return else ProcessRuntimeState.runningTest = true
        val test = TestDialog()
        val dialog = test.builder.show()
        val group = DataStore.currentGroup()

        val mainJob = runOnDefaultDispatcher {
            val testJobs = mutableListOf<Job>()
            val profilesList = HubDatabase.proxyDao.getByGroup(group.id).filter {
                if (icmpPing) {
                    if (it.requireBean().canICMPing()) {
                        return@filter true
                    }
                } else {
                    if (it.requireBean().canTCPing()) {
                        return@filter true
                    }
                }
                return@filter false
            }
            test.proxyN = profilesList.size
            val profiles = ConcurrentLinkedQueue(profilesList)
            repeat(DataStore.connectionTestConcurrent) {
                testJobs.add(launch(Dispatchers.IO) {
                    while (isActive) {
                        val profile = profiles.poll() ?: break

                        val testedBean = profile.requireBean().clone()
                        profile.status = 0
                        var address = testedBean.serverAddress
                        if (!address.isIpAddress()) {
                            try {
                                NieFiggerHub.underlyingNetwork!!.getAllByName(address).apply {
                                    if (isNotEmpty()) {
                                        address = this[0].hostAddress
                                    }
                                }
                            } catch (ignored: UnknownHostException) {
                            }
                        }
                        if (!isActive) break
                        if (!address.isIpAddress()) {
                            profile.status = 2
                            profile.error = app.getString(R.string.connection_test_domain_not_found)
                            test.update(profile, testedBean)
                            continue
                        }
                        try {
                            if (icmpPing) {
                                // removed
                            } else {
                                val socket =
                                    NieFiggerHub.underlyingNetwork?.socketFactory?.createSocket()
                                        ?: Socket()
                                try {
                                    socket.soTimeout = 3000
                                    socket.bind(InetSocketAddress(0))
                                    val start = SystemClock.elapsedRealtime()
                                    socket.connect(
                                        InetSocketAddress(
                                            address, testedBean.serverPort
                                        ), 3000
                                    )
                                    if (!isActive) break
                                    profile.status = 1
                                    profile.ping = (SystemClock.elapsedRealtime() - start).toInt()
                                    test.update(profile, testedBean)
                                } finally {
                                    socket.closeQuietly()
                                }
                            }
                        } catch (e: Exception) {
                            if (!isActive) break
                            val message = e.readableMessage

                            if (icmpPing) {
                                profile.status = 2
                                profile.error = getString(R.string.connection_test_unreachable)
                            } else {
                                profile.status = 2
                                when {
                                    !message.contains("failed:") -> profile.error =
                                        getString(R.string.connection_test_timeout)

                                    else -> when {
                                        message.contains("ECONNREFUSED") -> {
                                            profile.error =
                                                getString(R.string.connection_test_refused)
                                        }

                                        message.contains("ENETUNREACH") -> {
                                            profile.error =
                                                getString(R.string.connection_test_unreachable)
                                        }

                                        else -> {
                                            profile.status = 3
                                            profile.error = message
                                        }
                                    }
                                }
                            }
                            test.update(profile, testedBean)
                        }
                    }
                })
            }

            testJobs.joinAll()

            runOnMainDispatcher {
                test.cancel()
            }
        }
        test.cancel = cancel@{
            val completed = test.results.finish() ?: return@cancel
            test.dialogStatus.set(2)
            dialog.dismiss()
            mainJob.cancel()
            runOnDefaultDispatcher {
                try {
                    completed.forEach { result ->
                        try {
                            val stored = ProfileTestResultPersistence.store(
                                result.profileId, result.groupId, result.type, result.testedBean,
                                result.status, result.ping, result.error,
                            )
                            if (stored) ProfileManager.postUpdate(result.profileId)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logs.w(e)
                        }
                    }
                    GroupManager.postReload(group.id)
                } finally {
                    ProcessRuntimeState.runningTest = false
                }
            }
        }
        test.minimize = {
            test.dialogStatus.set(1)
            test.notification = ConnectionTestNotification(
                dialog.context,
                "[${group.displayName()}] ${getString(R.string.connection_test)}"
            )
            dialog.hide()
        }
    }

    // URL tests update profile cards in place instead of opening TestDialog.
    fun urlTest() {
        if (urlTestJob?.isActive == true) {
            urlTestJob?.cancel()
            return
        }
        if (ProcessRuntimeState.runningTest) return
        val groupId = DataStore.currentGroupId()
        urlTestJob = viewLifecycleOwner.lifecycleScope.launch {
            if (ProcessRuntimeState.runningTest) return@launch
            ProcessRuntimeState.runningTest = true
            urlTestRunning.value = true
            try {
                val profiles = withContext(Dispatchers.IO) {
                    HubDatabase.proxyDao.getByGroup(groupId)
                }
                urlTestPending.value = profiles.map { it.id }.toSet()
                val batch = UrlTestBatch(profiles)
                // Freeze URL and concurrency for this batch instead of reading
                // changing preferences independently in every worker.
                val tester = UrlTest((activity as? MainActivity)?.connection?.service)
                val workerCount = com.niefigger.hub.bg.proto.TestConcurrencyPolicy.workerCount(
                    DataStore.connectionTestConcurrent, profiles.size,
                    com.niefigger.hub.bg.proto.TestCoreAdmission.lowRamDevice
                )
                batch.run(workerCount) { profile ->
                    try {
                        // Snapshot before the builder mutates runtime-only bean fields.
                        val testedBean = profile.requireBean().clone()
                        val result = withContext(Dispatchers.IO) {
                            UrlTestOutcome.probe(
                                timeoutMessage = { app.getString(R.string.connection_test_timeout) },
                                refusedMessage = { app.getString(R.string.connection_test_refused) },
                                readableMessage = { it.readableMessage },
                                logControlFailure = { Logs.w(it) },
                            ) { tester.doTest(profile) }
                        }
                        ensureActive()
                        if (result != null) withContext(Dispatchers.IO) {
                            val (status, ping, error) = result
                            // A subscription refresh or edit can replace the bean
                            // while a latency probe is running. Commit only against
                            // the same configuration, atomically with the comparison.
                            val stored = ProfileTestResultPersistence.store(
                                profile.id, groupId, profile.type, testedBean, status, ping, error
                            )
                            if (stored) ProfileManager.postUpdate(profile.id)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                    } finally {
                        urlTestPending.value = urlTestPending.value - profile.id
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                urlTestPending.value = emptySet()
                urlTestRunning.value = false
                ProcessRuntimeState.runningTest = false
            }
        }
    }

    inner class GroupPagerAdapter : FragmentStateAdapter(this),
        ProfileManager.Listener,
        GroupManager.Listener {

        var selectedGroupIndex = 0
        var groupList: ArrayList<ProxyGroup> = ArrayList()
        var groupFragments: HashMap<Long, GroupFragment> = HashMap()

        private val pageRevision = java.util.concurrent.atomic.AtomicLong()

        fun reload(now: Boolean = false) {
            val ticket = pageRevision.incrementAndGet()

            if (!select) {
                groupPager.unregisterOnPageChangeCallback(updateSelectedCallback)
            }

            runOnDefaultDispatcher {
                val newGroupList = GroupPagerSelectionPolicy.loadGroups(
                    allGroups = { HubDatabase.groupDao.allGroups() },
                    createGroup = { HubDatabase.groupDao.createGroup(it) },
                    countByGroup = { HubDatabase.proxyDao.countByGroup(it) },
                )

                if (!select) {
                    val visible = SubscriptionProjection.read().visible(newGroupList) { HubDatabase.proxyDao.countByGroup(it) }
                    newGroupList.retainAll(visible.toSet())
                    if (newGroupList.isNotEmpty() && newGroupList.none { it.id == DataStore.selectedGroup })
                        DataStore.selectedGroup = newGroupList.first().id
                }
                val set = GroupPagerSelectionPolicy.selectPage(
                    newGroupList,
                    readSelected = { selectedItem?.groupId ?: DataStore.currentGroupId() },
                    previousGroups = { groupList },
                    readStoredSelection = { DataStore.selectedGroup },
                    writeStoredSelection = { DataStore.selectedGroup = it },
                    updateIndex = { selectedGroupIndex = it },
                )

                val runFunc = if (now) activity?.let { it::runOnUiThread } else groupPager::post
                if (runFunc != null) {
                    runFunc publish@{
                        if (ticket != pageRevision.get()) return@publish
                        groupList = newGroupList
                        notifyDataSetChanged()
                        if (set) groupPager.setCurrentItem(selectedGroupIndex, false)
                        val hideTab = groupList.size < 2
                        tabLayout?.let {
                            it.isGone = hideTab
                            toolbar.elevation = if (hideTab) 0F else dp2px(4).toFloat()
                        }
                        if (!select) {
                            groupPager.registerOnPageChangeCallback(updateSelectedCallback)
                        }
                    }
                }
            }
        }

        init {
            reload(true)
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun createFragment(position: Int): Fragment {
            return GroupFragment().apply {
                proxyGroup = groupList[position]
                groupFragments[proxyGroup.id] = this
                if (position == selectedGroupIndex) {
                    selected = true
                }
            }
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        override fun containsItem(itemId: Long): Boolean {
            return groupList.any { it.id == itemId }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            groupPager.post {
                if (groupList.any { it.id == group.id }) return@post
                groupList.add(group)

                if (groupList.any { !it.ungrouped }) groupPager.post {
                    tabLayout?.visibility = View.VISIBLE
                }

                notifyItemInserted(groupList.size - 1)
                groupPager.setCurrentItem(groupList.size - 1, true)
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            if (!select) { groupPager.post { reload() }; return }
            val index = groupList.indexOfFirst { it.id == groupId }
            if (index == -1) return

            groupPager.post {
                groupList.removeAt(index)
                notifyItemRemoved(index)
            }
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            val index = groupList.indexOfFirst { it.id == group.id }
            if (index == -1) return

            groupPager.post {
                groupList[index] = group
                tabLayout?.getTabAt(index)?.text = group.displayName()
                notifyItemChanged(index)
            }
        }

        override suspend fun groupUpdated(groupId: Long) = Unit

        override suspend fun onAdd(profile: ProxyEntity) {
            if (!select && profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT) {
                groupPager.post { reload() }
                return
            }
            if (groupList.find { it.id == profile.groupId } == null) {
                DataStore.selectedGroup = profile.groupId
                reload()
            }
        }

        override suspend fun onUpdated(data: TrafficData) = Unit

        override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) = Unit

        override suspend fun onRemoved(groupId: Long, profileId: Long) {
            val group = groupList.find { it.id == groupId } ?: return
            if (group.ungrouped && HubDatabase.proxyDao.countByGroup(groupId) == 0L) {
                reload()
            }
        }
    }

    class GroupFragment : Fragment() {

        lateinit var proxyGroup: ProxyGroup
        var selected = false

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?,
        ): View {
            return LayoutProfileListBinding.inflate(inflater).root
        }

        lateinit var undoManager: UndoSnackbarManager<ProxyEntity>
        var adapter: ConfigurationAdapter? = null

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)

            if (::proxyGroup.isInitialized) {
                outState.putParcelable("proxyGroup", proxyGroup)
            }
        }

        override fun onViewStateRestored(savedInstanceState: Bundle?) {
            super.onViewStateRestored(savedInstanceState)

            savedInstanceState?.parcelableCompat("proxyGroup", ProxyGroup::class.java)?.also {
                proxyGroup = it
                onViewCreated(requireView(), null)
            }
        }

        private val isEnabled: Boolean
            get() {
                return ProcessRuntimeState.serviceState.let { it.canStop || it == BaseService.State.Stopped }
            }

        lateinit var layoutManager: LinearLayoutManager
        lateinit var configurationListView: RecyclerView

        val select by lazy {
            try {
                (parentFragment as ConfigurationFragment).select
            } catch (e: Exception) {
                Logs.e(e)
                false
            }
        }
        val selectedItem by lazy {
            try {
                (parentFragment as ConfigurationFragment).selectedItem
            } catch (e: Exception) {
                Logs.e(e)
                null
            }
        }

        override fun onResume() {
            super.onResume()

            if (::configurationListView.isInitialized && configurationListView.size == 0) {
                configurationListView.adapter = adapter
                runOnDefaultDispatcher {
                    adapter?.reloadProfiles()
                }
            } else if (!::configurationListView.isInitialized) {
                onViewCreated(requireView(), null)
            }
            checkOrderMenu()
            configurationListView.requestFocus()
        }

        fun checkOrderMenu() {
            if (select || !NieFiggerHub.isTv) return

            val pf = requireParentFragment() as? ToolbarFragment ?: return
            val menu = pf.toolbar.menu
            val origin = menu.findItem(R.id.action_order_origin)
            val byName = menu.findItem(R.id.action_order_by_name)
            val byDelay = menu.findItem(R.id.action_order_by_delay)
            when (proxyGroup.order) {
                GroupOrder.ORIGIN -> {
                    origin.isChecked = true
                }

                GroupOrder.BY_NAME -> {
                    byName.isChecked = true
                }

                GroupOrder.BY_DELAY -> {
                    byDelay.isChecked = true
                }
            }

            fun updateTo(order: Int) {
                if (proxyGroup.order == order) return
                runOnDefaultDispatcher {
                    proxyGroup.order = order
                    GroupManager.updateGroup(proxyGroup)
                }
            }

            origin.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.ORIGIN)
                true
            }
            byName.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_NAME)
                true
            }
            byDelay.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_DELAY)
                true
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            if (!::proxyGroup.isInitialized) return

            configurationListView = view.findViewById(R.id.configuration_list)
            layoutManager = FixedLinearLayoutManager(configurationListView)
            configurationListView.layoutManager = layoutManager
            adapter = ConfigurationAdapter()
            ProfileManager.addListener(adapter!!)
            GroupManager.addListener(adapter!!)
            configurationListView.adapter = adapter
            configurationListView.setItemViewCacheSize(20)

            if (!select) {

                undoManager = UndoSnackbarManager(activity as MainActivity, adapter!!)

                ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
                ) {
                    override fun getSwipeDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ): Int {
                        return 0
                    }

                    override fun getDragDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) = if (isEnabled) super.getDragDirs(recyclerView, viewHolder) else 0

                    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    }

                    override fun onMove(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
                    ): Boolean {
                        adapter?.move(
                            viewHolder.bindingAdapterPosition, target.bindingAdapterPosition
                        )
                        return true
                    }

                    override fun clearView(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) {
                        super.clearView(recyclerView, viewHolder)
                        adapter?.commitMove()
                    }
                }).attachToRecyclerView(configurationListView)

            }

        }

        override fun onDestroy() {
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }

            super.onDestroy()

            if (!::undoManager.isInitialized) return
            undoManager.flush()
        }

        inner class ConfigurationAdapter : RecyclerView.Adapter<ConfigurationHolder>(),
            ProfileManager.Listener,
            GroupManager.Listener,
            UndoSnackbarManager.Interface<ProxyEntity> {
            private val listRevision = java.util.concurrent.atomic.AtomicLong()

            init {
                setHasStableIds(true)
            }

            var configurationIdList: MutableList<Long> = mutableListOf()
            val configurationList = LinkedHashMap<Long, ProxyEntity>()

            private fun getItem(profileId: Long): ProxyEntity {
                var profile = configurationList[profileId]
                if (profile == null) {
                    profile = ProfileManager.getProfile(profileId)
                    if (profile != null) {
                        configurationList[profileId] = profile
                    }
                }
                return profile!!
            }

            private fun getItemAt(index: Int) = getItem(configurationIdList[index])

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): ConfigurationHolder {
                return ConfigurationHolder(
                    LayoutInflater.from(parent.context)
                        .inflate(R.layout.layout_profile, parent, false)
                )
            }

            override fun getItemId(position: Int): Long {
                return configurationIdList[position]
            }

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int) {
                try {
                    val item = getItemAt(position)
                    holder.heading.intValue = when {
                        select || proxyGroup.type != GroupType.SUBSCRIPTION -> 0
                        position == 0 && item.isAutoGroup() -> R.string.as_sub_section
                        position > 0 && !item.isAutoGroup() && getItemAt(position - 1).isAutoGroup() -> R.string.as_sub_servers
                        else -> 0
                    }
                    holder.bind(item)
                } catch (ignored: NullPointerException) { // when group deleted
                }
            }

            override fun getItemCount(): Int {
                return configurationIdList.size
            }

            private val updated = DragCommitQueue<ProfileGroupListPersistence.ProfileOrderEdit>()

            fun filter(name: String) {
                if (name.isEmpty()) {
                    reloadProfiles()
                    return
                }
                configurationIdList.clear()
                configurationIdList.addAll(ProfileListPresentationPolicy.filteredIds(
                    configurationList, name, { it.displayName() }, { it.displayType() }, { it.displayAddress() }
                ))
                notifyDataSetChanged()
            }

            fun move(from: Int, to: Int) {
                if (getItemAt(from).groupId != proxyGroup.id || getItemAt(to).groupId != proxyGroup.id) return
                DragOrderPolicy.move(from, to,
                    itemAt = { getItemAt(it) },
                    placeAt = { index, item -> configurationIdList[index] = item.id },
                    readOrder = { it.userOrder },
                    writeOrder = { item, order -> item.userOrder = order },
                    markUpdated = { updated.stage(it.id, ProfileGroupListPersistence.ProfileOrderEdit(it.id, it.groupId, it.userOrder)) },
                )
                notifyItemMoved(from, to)
            }

            fun commitMove() {
                if (!updated.submit()) return
                runOnDefaultDispatcher {
                    try {
                        updated.drain { ProfileGroupListPersistence.saveProfileOrder(it) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.e(e)
                        onMainDispatcher {
                            if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())
                                .setMessage(e.message ?: getString(R.string.ui_order_save_failed))
                                .setPositiveButton(android.R.string.ok, null).show()
                        }
                    }
                }
            }

            fun remove(pos: Int) {
                if (pos < 0) return
                configurationIdList.removeAt(pos)
                notifyItemRemoved(pos)
            }

            override fun undo(actions: List<Pair<Int, ProxyEntity>>) {
                runOnDefaultDispatcher {
                    try {
                        ProfileGroupListPersistence.restoreProfiles(actions)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onMainDispatcher {
                            if (isAdded && view != null) MaterialAlertDialogBuilder(requireContext())
                                .setMessage(if (e is com.niefigger.hub.database.AutoSelectTopologyConflict) R.string.auto_select_topology_conflict
                                    else R.string.profile_invalid_definition)
                                .setPositiveButton(android.R.string.ok, null).show()
                        }
                        return@runOnDefaultDispatcher
                    }
                    NieFiggerHub.notifySelectorChanged(actions.map { it.second.groupId }, actions.map { it.second.id })
                    for ((index, item) in actions) {
                        configurationListView.post {
                            configurationList[item.id] = item
                            configurationIdList.add(index.coerceAtMost(configurationIdList.size), item.id)
                            notifyItemInserted(index.coerceAtMost(configurationIdList.size - 1))
                        }
                    }
                }
            }

            // профили уже удалены из базы в момент нажатия
            override fun commit(actions: List<Pair<Int, ProxyEntity>>) = Unit

            override suspend fun onAdd(profile: ProxyEntity) {
                if (!select && profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT) {
                    runOnDefaultDispatcher { reloadProfiles() }
                    return
                }
                if (profile.groupId != proxyGroup.id) return

                configurationListView.post {
                    if (::undoManager.isInitialized) {
                        undoManager.flush()
                    }
                    val pos = itemCount
                    configurationList[profile.id] = profile
                    configurationIdList.add(profile.id)
                    notifyItemInserted(pos)
                }
            }

            override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) {
                if (!select && profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT && !noTraffic) {
                    runOnDefaultDispatcher { reloadProfiles() }
                    return
                }
                if (profile.groupId != proxyGroup.id && (select || !profile.isAutoGroup())) return
                configurationListView.post {
                    val index = configurationIdList.indexOf(profile.id)
                    val oldProfile = configurationList[profile.id]
                    if (index < 0) return@post
                    configurationList[profile.id] = profile
                    if (::undoManager.isInitialized) {
                        undoManager.flush()
                    }
                    notifyItemChanged(index)
                    //
                    if (noTraffic && oldProfile != null) {
                        runOnDefaultDispatcher {
                            onUpdated(
                                TrafficData(
                                    id = profile.id,
                                    rx = oldProfile.rx,
                                    tx = oldProfile.tx
                                )
                            )
                        }
                    }
                }
            }

            override suspend fun onUpdated(data: TrafficData) {
                try {
                    val index = configurationIdList.indexOf(data.id)
                    if (index != -1) {
                        val holder = layoutManager.findViewByPosition(index)
                            ?.let { configurationListView.getChildViewHolder(it) } as ConfigurationHolder?
                        if (holder != null) {
                            onMainDispatcher {
                                holder.bind(holder.entity, data)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }

            override suspend fun onRemoved(groupId: Long, profileId: Long) {
                if (select && groupId != proxyGroup.id) return
                configurationListView.post {
                    val index = configurationIdList.indexOf(profileId)
                    configurationList.remove(profileId)
                    if (index >= 0) {
                        configurationIdList.removeAt(index)
                        notifyItemRemoved(index)
                        if (index < configurationIdList.size) notifyItemChanged(index)
                    }
                }
            }

            override suspend fun groupAdd(group: ProxyGroup) = Unit
            override suspend fun groupRemoved(groupId: Long) {
                if (!select && proxyGroup.id != groupId) runOnDefaultDispatcher { reloadProfiles() }
            }

            override suspend fun groupUpdated(group: ProxyGroup) {
                if (group.id != proxyGroup.id) return
                proxyGroup = group
                reloadProfiles()
            }

            override suspend fun groupUpdated(groupId: Long) {
                if (groupId != proxyGroup.id) return
                proxyGroup = HubDatabase.groupDao.getById(groupId)!!
                reloadProfiles()
            }

            fun reloadProfiles() {
                val ticket = listRevision.incrementAndGet()
                val rows = if (select) HubDatabase.proxyDao.getByGroup(proxyGroup.id)
                    else SubscriptionProjection.rows(proxyGroup.id)
                val ordered = ProfileListPresentationPolicy.sorted(
                    rows, proxyGroup.order,
                    { it.displayName() }, { it.status }, { it.ping }
                )

                val newProfiles = if (!select && proxyGroup.type == GroupType.SUBSCRIPTION)
                    ordered.sortedBy { !it.isAutoGroup() } else ordered
                val newProfileIds = newProfiles.map { it.id }

                var selectedProfileIndex = -1

                if (selected) {
                    val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
                    selectedProfileIndex = newProfileIds.indexOf(selectedProxy)
                }

                configurationListView.post {
                    if (ticket != listRevision.get()) return@post
                    configurationList.clear()
                    configurationList.putAll(newProfiles.associateBy { it.id })
                    configurationIdList.clear()
                    configurationIdList.addAll(newProfileIds)
                    notifyDataSetChanged()

                    if (selectedProfileIndex != -1) {
                        configurationListView.scrollTo(selectedProfileIndex, true)
                    } else if (newProfiles.isNotEmpty()) {
                        configurationListView.scrollTo(0, true)
                    }

                }
            }

        }

 
        inner class ConfigurationHolder(val view: View) : RecyclerView.ViewHolder(view),
            PopupMenu.OnMenuItemClickListener {

            val heading = androidx.compose.runtime.mutableIntStateOf(0)
            lateinit var entity: ProxyEntity

            private val cardState = kotlinx.coroutines.flow.MutableStateFlow<com.niefigger.hub.ui.compose.ProfileUiState?>(null)
            private val composeView = view.findViewById<androidx.compose.ui.platform.ComposeView>(R.id.profile_compose)
            private var editAction: () -> Unit = {}
            private var removeAction: () -> Unit = {}
            private var shareAction: () -> Unit = {}

            init {
                composeView.setContent {
                    val state = cardState.collectAsState().value
                    val pending = (parentFragment as? ConfigurationFragment)?.urlTestPending?.collectAsState()?.value.orEmpty()
                    if (state != null) {
                        com.niefigger.hub.ui.compose.HubTheme {
                            androidx.compose.foundation.layout.Column {
                            if (heading.intValue != 0) androidx.compose.material3.Text(
                                androidx.compose.ui.res.stringResource(heading.intValue),
                                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.primary)
                            com.niefigger.hub.ui.compose.ProfileCard(
                                name = state.name, protocol = state.protocol, address = state.address,
                                status = state.status, selected = state.selected,
                                onSelect = { view.performClick() },
                                onEdit = { editAction() }, onMore = {},
                                menuKey = state.id, canShare = state.canShare,
                                onShare = { shareAction() },
                                onRemove = { removeAction() },
                                traffic = state.traffic, actionsVisible = !select,
                                editEnabled = state.editEnabled,
                                readOnlyDetails = state.readOnlyDetails,
                                testing = state.id in pending,
                                statusColor = when (state.statusCode) {
                                    1 -> if (androidx.compose.foundation.isSystemInDarkTheme()) androidx.compose.ui.graphics.Color(0xFFA5D6A7) else androidx.compose.ui.graphics.Color(0xFF276738)
                                    2, 3 -> androidx.compose.material3.MaterialTheme.colorScheme.error
                                    else -> androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                onStatus = state.errorDetail?.let { detail -> { alert(detail).tryToShow(); Unit } }
                            )
                            }
                        }
                    }
                }
            }

            private fun renderSelection(selected: Boolean) {
                cardState.value = cardState.value?.copy(selected = selected)
            }

            fun bind(proxyEntity: ProxyEntity, trafficData: TrafficData? = null) {
                val pf = parentFragment as? ConfigurationFragment ?: return

                entity = proxyEntity

                val legacyNeko = proxyEntity.type == ProxyEntity.TYPE_NEKO
                val autoSelect = proxyEntity.isAutoGroup()
                if (legacyNeko) {
                    view.setOnClickListener { alert(ProxyEntity.LEGACY_NEKO_UNSUPPORTED).tryToShow() }
                } else if (select) {
                    view.setOnClickListener {
                        (requireActivity() as SelectCallback).returnProfile(proxyEntity.id)
                    }
                } else {
                    view.setOnClickListener {
                        // Clicks arrive on Main. Persist in click order, not in
                        // independently scheduled background coroutines.
                        val lastSelected = DataStore.selectedProxy
                        if (lastSelected != proxyEntity.id) {
                            DataStore.selectedProxy = proxyEntity.id
                            if (entity.id == proxyEntity.id) renderSelection(true)
                            NieFiggerHub.requestProfileSelection()
                            runOnDefaultDispatcher {
                                ProfileManager.postUpdate(lastSelected, true)
                                ProfileManager.postUpdate(proxyEntity.id, true)
                            }
                        } else if (NieFiggerHub.isTv) {
                            if (ProcessRuntimeState.serviceState.started) {
                                NieFiggerHub.stopService()
                            } else {
                                NieFiggerHub.startService()
                            }
                        }

                    }
                }

                val rx = trafficData?.rx ?: proxyEntity.rx
                val tx = trafficData?.tx ?: proxyEntity.tx
                val traffic = if (rx + tx != 0L) view.context.getString(
                    R.string.traffic, Formatter.formatFileSize(view.context, tx),
                    Formatter.formatFileSize(view.context, rx)
                ) else ""
                val address = when (proxyEntity.type) {
                    ProxyEntity.TYPE_USER_AUTO_SELECT -> getString(R.string.ase_mine)
                    ProxyEntity.TYPE_AUTO_SELECT -> getString(R.string.ase_provider)
                    else -> proxyEntity.displayAddress()
                }
                val errorDetail = if (legacyNeko) ProxyEntity.LEGACY_NEKO_UNSUPPORTED else if (proxyEntity.status == 3) proxyEntity.error ?: "<?>" else null
                val status = if (legacyNeko) ProxyEntity.LEGACY_NEKO_UNSUPPORTED else when (proxyEntity.status) {
                    1 -> getString(R.string.available, proxyEntity.ping)
                    2 -> proxyEntity.error.orEmpty()
                    3 -> Protocols.genFriendlyMsg(errorDetail!!).let { if (it != errorDetail) it else getString(R.string.unavailable) }
                    else -> ""
                }
                editAction = {
                    if (!legacyNeko && (autoSelect || !ProcessRuntimeState.serviceState.started || DataStore.currentProfile != proxyEntity.id)) {
                        view.context.startActivity(proxyEntity.settingIntent(view.context, proxyGroup.type == GroupType.SUBSCRIPTION))
                    }
                }
                removeAction = remove@{
                    if (DataStore.selectedProxy == proxyEntity.id || (ProcessRuntimeState.serviceState.started && DataStore.currentProfile == proxyEntity.id)) return@remove
                    if (proxyEntity.type == ProxyEntity.TYPE_USER_AUTO_SELECT) {
                        MaterialAlertDialogBuilder(requireContext()).setMessage(R.string.ase_remove)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.delete) { _, _ ->
                                runOnDefaultDispatcher {
                                    try {
                                        if (DataStore.selectedProxy != proxyEntity.id &&
                                            !(ProcessRuntimeState.serviceState.started && DataStore.currentProfile == proxyEntity.id))
                                            ProfileManager.deleteEditedProfile(proxyEntity.groupId, proxyEntity.id)
                                    } catch (_: Exception) {
                                        onMainDispatcher {
                                            if (isAdded) MaterialAlertDialogBuilder(requireContext())
                                                .setMessage(R.string.profile_delete_single_failed)
                                                .setPositiveButton(android.R.string.ok, null).show()
                                        }
                                    }
                                }
                            }.show()
                        return@remove
                    }
                    adapter?.let {
                        val index = it.configurationIdList.indexOf(proxyEntity.id)
                        if (index < 0) return@let
                        runOnDefaultDispatcher {
                            try {
                                val removed = ProfileManager.deleteProfiles(listOf(proxyEntity.id))
                                if (removed.isNotEmpty()) onMainDispatcher {
                                    if (isAdded && view != null) undoManager.remove(index to removed.single())
                                }
                            } catch (e: Exception) {
                                onMainDispatcher {
                                    if (isAdded) MaterialAlertDialogBuilder(requireContext())
                                        .setMessage(e.message ?: getString(R.string.profile_delete_single_failed))
                                        .setPositiveButton(android.R.string.ok, null).show()
                                }
                            }
                        }
                    }
                }
                cardState.value = com.niefigger.hub.ui.compose.ProfileUiState(
                    id = proxyEntity.id, name = proxyEntity.displayName().orEmpty(),
                    protocol = proxyEntity.displayType().orEmpty(), address = address,
                    traffic = traffic, status = status, statusCode = if (legacyNeko) 3 else proxyEntity.status,
                    errorDetail = errorDetail,
                    selected = (selectedItem?.id ?: DataStore.selectedProxy) == proxyEntity.id,
                    editEnabled = !legacyNeko && !(ProcessRuntimeState.serviceState.started && DataStore.currentProfile == proxyEntity.id),
                    canShare = !select && proxyEntity.nekoBean == null && !autoSelect,
                    readOnlyDetails = autoSelect
                )
                shareAction = {}
                if (autoSelect) return
                runOnDefaultDispatcher {
                    fun showShare(anchor: View) {
                        val popup = PopupMenu(requireContext(), anchor, android.view.Gravity.END)
                        popup.menuInflater.inflate(R.menu.profile_share_menu, popup.menu)

                        if (!ProfileQrPayload.supports(proxyEntity, ProfileQrPayload.Format.STANDARD)) {
                            popup.menu.findItem(R.id.action_group_qr)?.subMenu?.removeItem(R.id.action_standard_qr)
                            popup.menu.findItem(R.id.action_group_clipboard)?.subMenu?.removeItem(R.id.action_standard_clipboard)
                        }
                        if (!ProfileQrPayload.supports(proxyEntity, ProfileQrPayload.Format.SN)) {
                            popup.menu.findItem(R.id.action_group_qr)?.subMenu?.removeItem(R.id.action_universal_qr)
                            popup.menu.findItem(R.id.action_group_clipboard)?.subMenu?.removeItem(R.id.action_universal_clipboard)
                        }

                        if (proxyEntity.nekoBean != null) {
                            popup.menu.removeItem(R.id.action_group_configuration)
                            popup.menu.removeItem(R.id.action_group_qr)
                            popup.menu.removeItem(R.id.action_group_clipboard)
                        } else {
                            if (!ProfileQrPayload.supports(proxyEntity, ProfileQrPayload.Format.XRAY_MODERN)) {
                                popup.menu.findItem(R.id.action_group_qr)?.subMenu?.removeItem(R.id.action_xray_qr)
                                popup.menu.findItem(R.id.action_group_configuration)?.subMenu?.apply {
                                    removeItem(R.id.action_xray_export_clipboard)
                                    removeItem(R.id.action_xray_export_file)
                                }
                            }
                            if (!ProfileQrPayload.supports(proxyEntity, ProfileQrPayload.Format.XRAY_LEGACY)) {
                                popup.menu.findItem(R.id.action_group_qr)?.subMenu?.removeItem(R.id.action_xray_legacy_qr)
                                popup.menu.findItem(R.id.action_group_configuration)?.subMenu?.apply {
                                    removeItem(R.id.action_xray_legacy_clipboard)
                                    removeItem(R.id.action_xray_legacy_file)
                                }
                            }
                        }

                        popup.setOnMenuItemClickListener(this@ConfigurationHolder)
                        popup.show()
                    }

                    onMainDispatcher {
                        if (entity.id == proxyEntity.id) {
                            shareAction = { showShare(composeView) }
                        }
                    }
                }
            }

            fun showCode(link: String, displayName: String) {
                QRCodeDialog(link, displayName).showAllowingStateLoss(parentFragmentManager)
            }

            fun export(link: String) {
                val success = NieFiggerHub.trySetPrimaryClip(link)
                (activity as MainActivity).snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            override fun onMenuItemClick(item: MenuItem): Boolean {
                if (entity.isAutoGroup()) return false
                try {
                    val displayName = entity.displayName()!!
                    when (item.itemId) {
                        R.id.action_standard_qr -> showCode(ProfileQrPayload.build(entity, ProfileQrPayload.Format.STANDARD), displayName)
                        R.id.action_xray_qr, R.id.action_xray_legacy_qr -> showCode(
                            ProfileQrPayload.build(entity,
                                if (item.itemId == R.id.action_xray_legacy_qr) ProfileQrPayload.Format.XRAY_LEGACY
                                else ProfileQrPayload.Format.XRAY_MODERN), displayName
                        )
                        R.id.action_standard_clipboard -> export(entity.toStdLink())
                        R.id.action_universal_qr, R.id.action_universal_clipboard -> {
                            if (entity.type == ProxyEntity.TYPE_CHAIN) {
                                val selected = entity
                                val qr = item.itemId == R.id.action_universal_qr
                                runOnDefaultDispatcher {
                                    try {
                                        val group = HubDatabase.groupDao.getById(selected.groupId)
                                        require(group == null || (group.frontProxy <= 0L && group.landingProxy <= 0L)) {
                                            getString(R.string.portable_chain_group_proxies)
                                        }
                                        val link = ProfileQrPayload.build(selected, ProfileQrPayload.Format.SN) {
                                            ProfileManager.getProfile(it)
                                        }
                                        onMainDispatcher { if (qr) showCode(link, displayName) else export(link) }
                                    } catch (e: Exception) {
                                        onMainDispatcher { (activity as? MainActivity)?.snackbar(e.readableMessage)?.show() }
                                    }
                                }
                            } else if (item.itemId == R.id.action_universal_qr) showCode(
                                ProfileQrPayload.build(entity, ProfileQrPayload.Format.SN), displayName
                            )
                            else export(entity.requireBean().toUniversalLink())
                        }

                        R.id.action_config_export_clipboard -> export(entity.exportConfig().first)
                        R.id.action_xray_export_clipboard, R.id.action_xray_legacy_clipboard -> export(
                            XrayJsonExport.export(entity.requireBean(),
                                if (item.itemId == R.id.action_xray_legacy_clipboard) XrayJsonExport.Format.LEGACY
                                else XrayJsonExport.Format.MODERN).first
                        )
                        R.id.action_config_export_file, R.id.action_xray_export_file, R.id.action_xray_legacy_file -> {
                            val cfg = when (item.itemId) {
                                R.id.action_xray_export_file -> XrayJsonExport.export(entity.requireBean(), XrayJsonExport.Format.MODERN)
                                R.id.action_xray_legacy_file -> XrayJsonExport.export(entity.requireBean(), XrayJsonExport.Format.LEGACY)
                                else -> entity.exportConfig()
                            }
                            DataStore.serverConfig = cfg.first
                            startFilesForResult(
                                (parentFragment as ConfigurationFragment).let { parent ->
                                    if (cfg.second.endsWith(".json", ignoreCase = true)) parent.exportConfig else parent.exportConfigText
                                }, cfg.second
                            )
                        }
                    }
                } catch (e: QrFailure) {
                    (activity as MainActivity).snackbar(e.messageRes).show()
                    return true
                } catch (e: Exception) {
                    Logs.w(e)
                    (activity as MainActivity).snackbar(e.readableMessage).show()
                    return true
                }
                return true
            }
        }

    }

    private val exportConfig =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json"), ::writeExportedConfig)
    private val exportConfigText =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::writeExportedConfig)

    private fun writeExportedConfig(data: android.net.Uri?) {
            if (data != null) {
                runOnDefaultDispatcher {
                    try {
                        (requireActivity() as MainActivity).contentResolver.openOutputStream(data)!!
                            .bufferedWriter()
                            .use {
                                it.write(DataStore.serverConfig)
                            }
                        onMainDispatcher {
                            snackbar(getString(R.string.action_export_msg)).show()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            snackbar(e.readableMessage).show()
                        }
                    }

                }
            }
        }

    private fun cancelSearch(searchView: SearchView) {
        searchView.onActionViewCollapsed()
        searchView.clearFocus()
    }

}
