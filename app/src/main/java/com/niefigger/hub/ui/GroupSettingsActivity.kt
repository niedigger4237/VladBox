package com.niefigger.hub.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.preference.*
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.niefigger.hub.GroupType
import com.niefigger.hub.Key
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.serialization.applyDefaultValues
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.ui.layout.ListListener
import com.niefigger.hub.widget.OutboundPreference
import kotlinx.parcelize.Parcelize
import com.niefigger.hub.ui.SimpleMenuPreference

@Suppress("UNCHECKED_CAST")
class GroupSettingsActivity(
    @LayoutRes resId: Int = R.layout.layout_config_settings,
) : ThemedActivity(resId),
    OnPreferenceDataStoreChangeListener {

    val editorRevision = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val nativeEditor get() = !NieFiggerHub.isTv
    fun refreshEditor() { editorRevision.value++ }
    fun editorSave() { runOnDefaultDispatcher { saveAndExit() } }
    fun editorDelete() {
        if (DataStore.editingId == 0L) finish()
        else DeleteConfirmationDialogFragment().apply {
            arg(GroupIdArg(DataStore.editingId))
            key()
        }.show(supportFragmentManager, null)
    }
    private fun showNativeEditor() {
        val host = androidx.compose.ui.platform.ComposeView(this)
        setContentView(host)
        com.niefigger.hub.ui.compose.installGroupEditor(this, host)
    }

    private lateinit var frontProxyPreference: OutboundPreference
    private lateinit var landingProxyPreference: OutboundPreference

    fun ProxyGroup.init() {
        DataStore.groupName = name ?: ""
        DataStore.groupType = type
        DataStore.groupOrder = order
        DataStore.groupIsSelector = isSelector

        DataStore.frontProxy = frontProxy
        DataStore.landingProxy = landingProxy
        DataStore.frontProxyTmp = if (frontProxy >= 0) 3 else 0
        DataStore.landingProxyTmp = if (landingProxy >= 0) 3 else 0

        val subscription = subscription ?: SubscriptionBean().applyDefaultValues()
        DataStore.subscriptionLink = subscription.link
        DataStore.subscriptionForceResolve = subscription.forceResolve
        DataStore.subscriptionDeduplication = subscription.deduplication
        DataStore.subscriptionUpdateWhenConnectedOnly = subscription.updateWhenConnectedOnly
        DataStore.subscriptionUserAgent = subscription.customUserAgent
        DataStore.subscriptionRequestHeaders = subscription.requestHeaders.orEmpty()
        DataStore.subscriptionSelection = subscription.selectionMode
        DataStore.subscriptionCleanup = subscription.loopbackMode
        DataStore.subscriptionResponseFormat = subscription.responseFormat ?: SubscriptionBean.FORMAT_AUTO
        DataStore.subscriptionSendDeviceId = subscription.sendDeviceId == true
        DataStore.subscriptionSendDeviceInfo = subscription.sendDeviceInfo == true
        DataStore.subscriptionAutoUpdate = subscription.autoUpdate
        DataStore.subscriptionAutoUpdateDelay = subscription.autoUpdateDelay
    }

    fun ProxyGroup.serialize() {
        name = DataStore.groupName.takeIf { it.isNotBlank() } ?: "My group"
        type = DataStore.groupType
        order = DataStore.groupOrder
        isSelector = DataStore.groupIsSelector

        frontProxy = if (DataStore.frontProxyTmp == 3) DataStore.frontProxy else -1
        landingProxy = if (DataStore.landingProxyTmp == 3) DataStore.landingProxy else -1

        val isSubscription = type == GroupType.SUBSCRIPTION
        if (isSubscription) {
            subscription = (subscription ?: SubscriptionBean().applyDefaultValues()).apply {
                if (link != DataStore.subscriptionLink) legacyDeviceId = false
                link = DataStore.subscriptionLink
                forceResolve = DataStore.subscriptionForceResolve
                deduplication = DataStore.subscriptionDeduplication
                updateWhenConnectedOnly = DataStore.subscriptionUpdateWhenConnectedOnly
                customUserAgent = DataStore.subscriptionUserAgent
                requestHeaders = DataStore.subscriptionRequestHeaders
                selectionMode = DataStore.subscriptionSelection
                loopbackMode = DataStore.subscriptionCleanup
                responseFormat = DataStore.subscriptionResponseFormat
                sendDeviceId = DataStore.subscriptionSendDeviceId
                sendDeviceInfo = DataStore.subscriptionSendDeviceInfo
                autoUpdate = DataStore.subscriptionAutoUpdate
                autoUpdateDelay = DataStore.subscriptionAutoUpdateDelay
            }
        }
    }

    fun needSave(): Boolean {
        if (!DataStore.dirty) return false
        return true
    }

    fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.group_preferences)

        frontProxyPreference = findPreference(Key.GROUP_FRONT_PROXY)!!
        frontProxyPreference.apply {
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == "3") {
                    selectProfileForAddFront.launch(
                        Intent(this@GroupSettingsActivity, ProfileSelectActivity::class.java)
                    )
                    false
                } else {
                    true
                }
            }
        }
        landingProxyPreference = findPreference(Key.GROUP_LANDING_PROXY)!!
        landingProxyPreference.apply {
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == "3") {
                    selectProfileForAddLanding.launch(
                        Intent(this@GroupSettingsActivity, ProfileSelectActivity::class.java)
                    )
                    false
                } else {
                    true
                }
            }
        }

        val groupType = findPreference<SimpleMenuPreference>(Key.GROUP_TYPE)!!
        val groupSubscription = findPreference<PreferenceCategory>(Key.GROUP_SUBSCRIPTION)!!
        fun addSelectionOption(prefKey: String, titleId: Int, arrayId: Int) {
            groupSubscription.addPreference(ListPreference(requireContext()).apply {
                key = prefKey
                setTitle(titleId)
                entries = resources.getStringArray(arrayId)
                entryValues = Array(entries.size) { it.toString() }
                summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            })
        }
        addSelectionOption("subscriptionSelection", R.string.as_sub_mode, R.array.as_sub_modes)
        addSelectionOption("subscriptionCleanup", R.string.as_sub_remove, R.array.as_sub_cleanup)
        val subscriptionUpdate = findPreference<PreferenceCategory>(Key.SUBSCRIPTION_UPDATE)!!

        fun updateGroupType(groupType: Int = DataStore.groupType) {
            val isSubscription = groupType == GroupType.SUBSCRIPTION
            groupSubscription.isVisible = isSubscription
            subscriptionUpdate.isVisible = isSubscription
        }
        updateGroupType()
        groupType.setOnPreferenceChangeListener { _, newValue ->
            updateGroupType((newValue as String).toInt())
            true
        }

        findPreference<EditTextPreference>(Key.SUBSCRIPTION_REQUEST_HEADERS)!!.setOnPreferenceChangeListener { _, value ->
            com.niefigger.hub.subscription.http.SubscriptionRequestOptions.validHeaders(value.toString())
        }

        val subscriptionAutoUpdate =
            findPreference<SwitchPreference>(Key.SUBSCRIPTION_AUTO_UPDATE)!!
        val subscriptionAutoUpdateDelay =
            findPreference<EditTextPreference>(Key.SUBSCRIPTION_AUTO_UPDATE_DELAY)!!

        subscriptionAutoUpdateDelay.isEnabled = subscriptionAutoUpdate.isChecked
        subscriptionAutoUpdateDelay.setOnPreferenceChangeListener { _, newValue ->
            val delay = (newValue as String).toIntOrNull()
            if (delay == null) {
                false
            } else {
                delay >= 15
            }
        }
        subscriptionAutoUpdate.setOnPreferenceChangeListener { _, newValue ->
            subscriptionAutoUpdateDelay.isEnabled = (newValue as Boolean)
            true
        }
    }

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                runOnDefaultDispatcher {
                    (requireActivity() as GroupSettingsActivity).saveAndExit()
                }
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @Parcelize
    data class GroupIdArg(val groupId: Long) : Parcelable
    class DeleteConfirmationDialogFragment : AlertDialogFragment<GroupIdArg, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.delete_group_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                val host = requireActivity()
                runOnDefaultDispatcher {
                    try {
                        GroupManager.deleteGroup(arg.groupId)
                        onMainDispatcher { if (!host.isFinishing) host.finish() }
                    } catch (e: Exception) {
                        onMainDispatcher {
                            if (!host.isFinishing && !host.isDestroyed)
                                com.google.android.material.dialog.MaterialAlertDialogBuilder(host)
                                    .setMessage(e.message ?: "Unable to delete")
                                    .setPositiveButton(android.R.string.ok, null).show()
                        }
                    }
                }
            }
            setNegativeButton(R.string.no, null)
        }
    }

    companion object {
        const val EXTRA_GROUP_ID = "id"
    }

    @SuppressLint("CommitTransaction")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installBackGuard({ needSave() }) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        }
        if (!nativeEditor) setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.group_settings)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        if (savedInstanceState == null) {
            val editingId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
            DataStore.editingId = editingId
            runOnDefaultDispatcher {
                if (editingId == 0L) {
                    ProxyGroup().init()
                } else {
                    val entity = HubDatabase.groupDao.getById(editingId)
                    if (entity == null) {
                        onMainDispatcher {
                            finish()
                        }
                        return@runOnDefaultDispatcher
                    }
                    entity.init()
                }

                onMainDispatcher {
                    if (nativeEditor) showNativeEditor() else supportFragmentManager.beginTransaction()
                        .replace(R.id.settings, MyPreferenceFragmentCompat())
                        .commit()

                    DataStore.dirty = false
                    DataStore.profileCacheStore.registerChangeListener(this@GroupSettingsActivity)
                }
            }

        } else if (nativeEditor) {
            showNativeEditor()
            DataStore.profileCacheStore.registerChangeListener(this)
        }

    }

    suspend fun saveAndExit() {
        if (DataStore.groupType == GroupType.SUBSCRIPTION &&
            !com.niefigger.hub.subscription.http.SubscriptionRequestOptions.validHeaders(DataStore.subscriptionRequestHeaders)) {
            onMainDispatcher {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GroupSettingsActivity)
                    .setMessage(R.string.subscription_headers_invalid)
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }

        val editingId = DataStore.editingId
        try {
            if (editingId == 0L) {
                GroupManager.createGroup(ProxyGroup().apply { serialize() })
            } else if (needSave()) {
                val entity = HubDatabase.groupDao.getById(DataStore.editingId)
                if (entity == null) {
                    finish()
                    return
                }
                val keepUserInfo = (entity.type == GroupType.SUBSCRIPTION &&
                        DataStore.groupType == GroupType.SUBSCRIPTION &&
                        entity.subscription?.link == DataStore.subscriptionLink)
                if (!keepUserInfo) {
                    entity.subscription?.subscriptionUserinfo = "";
                }
                GroupManager.updateGroup(entity.apply { serialize() })
            }
        } catch (e: IllegalArgumentException) {
            if (e !is AutoSelectTopologyConflict && e !is com.niefigger.hub.config.wireguard.proton.HandshakeIssue) throw e
            onMainDispatcher {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GroupSettingsActivity)
                    .setMessage(if (e is AutoSelectTopologyConflict) R.string.auto_select_topology_conflict else R.string.hd_group)
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            return
        }
        finish()

    }

    val child by lazy { supportFragmentManager.findFragmentById(R.id.settings) as MyPreferenceFragmentCompat }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (nativeEditor) return false
        menuInflater.inflate(R.menu.profile_config_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem) =
        if (item.itemId == android.R.id.home) onSupportNavigateUp() else child.onOptionsItemSelected(item)


    override fun onSupportNavigateUp(): Boolean = super.onSupportNavigateUp()

    override fun onDestroy() {
        DataStore.profileCacheStore.unregisterChangeListener(this)
        super.onDestroy()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key != Key.PROFILE_DIRTY) {
            DataStore.dirty = true
        }
    }

    class MyPreferenceFragmentCompat : PreferenceFragmentCompat() {

        var activity: GroupSettingsActivity? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.profileCacheStore
            try {
                activity = (requireActivity() as GroupSettingsActivity).apply {
                    createPreferences(savedInstanceState, rootKey)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    NieFiggerHub.application,
                    "Error on createPreferences, please try again.",
                    Toast.LENGTH_SHORT
                ).show()
                Logs.e(e)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)
        }

        override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
            R.id.action_delete -> {
                if (DataStore.editingId == 0L) {
                    requireActivity().finish()
                } else {
                    DeleteConfirmationDialogFragment().apply {
                        arg(GroupIdArg(DataStore.editingId))
                        key()
                    }.show(parentFragmentManager, null)
                }
                true
            }

            R.id.action_apply -> {
                runOnDefaultDispatcher {
                    activity?.saveAndExit()
                }
                true
            }

            else -> false
        }

    }

    object PasswordSummaryProvider : Preference.SummaryProvider<EditTextPreference> {

        override fun provideSummary(preference: EditTextPreference): CharSequence {
            val text = preference.text
            return if (text.isNullOrBlank()) {
                preference.context.getString(androidx.preference.R.string.not_set)
            } else {
                "\u2022".repeat(text.length)
            }
        }

    }

    val selectProfileForAddFront = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(
                it.data!!.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0)
            ) ?: return@runOnDefaultDispatcher
            val hd = AutoSelectTopologyPolicy.containsHandshake(listOf(profile.id), ProfileManager::getProfile)
            if (hd || AutoSelectTopologyPolicy.containsAutoSelect(listOf(profile.id), ProfileManager::getProfile)) {
                onMainDispatcher {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GroupSettingsActivity)
                        .setMessage(if (hd) R.string.hd_group else R.string.auto_select_topology_conflict)
                        .setPositiveButton(android.R.string.ok, null).show()
                }
                return@runOnDefaultDispatcher
            }
            DataStore.frontProxy = profile.id
            onMainDispatcher {
                if (nativeEditor) { DataStore.frontProxyTmp = 3; refreshEditor() }
                else frontProxyPreference.value = "3"
            }
        }
    }

    val selectProfileForAddLanding = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(
                it.data!!.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0)
            ) ?: return@runOnDefaultDispatcher
            val hd = AutoSelectTopologyPolicy.containsHandshake(listOf(profile.id), ProfileManager::getProfile)
            if (hd || AutoSelectTopologyPolicy.containsAutoSelect(listOf(profile.id), ProfileManager::getProfile)) {
                onMainDispatcher {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@GroupSettingsActivity)
                        .setMessage(if (hd) R.string.hd_group else R.string.auto_select_topology_conflict)
                        .setPositiveButton(android.R.string.ok, null).show()
                }
                return@runOnDefaultDispatcher
            }
            DataStore.landingProxy = profile.id
            onMainDispatcher {
                if (nativeEditor) { DataStore.landingProxyTmp = 3; refreshEditor() }
                else landingProxyPreference.value = "3"
            }
        }
    }

}