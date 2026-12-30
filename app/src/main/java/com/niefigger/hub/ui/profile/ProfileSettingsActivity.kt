package com.niefigger.hub.ui.profile

import android.annotation.SuppressLint
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.component1
import androidx.activity.result.component2
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.*
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.GroupManager
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProfileEditConflict
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.preference.OnPreferenceDataStoreChangeListener
import com.niefigger.hub.databinding.LayoutGroupPickerItemBinding
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.util.serialization.applyDefaultValues
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.util.coroutines.runOnMainDispatcher
import com.niefigger.hub.ui.ThemedActivity
import kotlinx.parcelize.Parcelize
import kotlin.properties.Delegates

@Suppress("UNCHECKED_CAST")
abstract class ProfileSettingsActivity<T : AbstractBean>(
    @LayoutRes resId: Int = R.layout.layout_config_settings,
) : ThemedActivity(resId), OnPreferenceDataStoreChangeListener {

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                val host = requireActivity() as ProfileSettingsActivity<*>
                runOnDefaultDispatcher {
                    host.saveAndExit()
                }
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @Parcelize
    data class ProfileIdArg(val profileId: Long, val groupId: Long) : Parcelable
    class DeleteConfirmationDialogFragment : AlertDialogFragment<ProfileIdArg, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.delete_confirm_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                val host = requireActivity() as ProfileSettingsActivity<*>
                val confirmed = arg
                runOnDefaultDispatcher {
                    host.deleteProfileAndExit(confirmed)
                }
            }
            setNegativeButton(R.string.no, null)
        }
    }

    companion object {
        const val EXTRA_PROFILE_ID = "id"
        const val EXTRA_IS_SUBSCRIPTION = "sub"
    }

    abstract fun createEntity(): T
    abstract fun T.init()
    abstract fun T.serialize()

    internal val editorProfileId by lazy { intent.getLongExtra(EXTRA_PROFILE_ID, 0L) }
    private lateinit var editorSession: ProfileEditorSession
    internal val chainEditorState get() = editorSession.chainState
    internal val wireGuardFileState get() = editorSession.wireGuardFiles
    internal var customConfigEditorState: CustomConfigEditorState?
        get() = editorSession.customConfigState
        set(value) { editorSession.customConfigState = value }
    internal var v2RayEditorBean: com.niefigger.hub.fmt.v2ray.StandardV2RayBean?
        get() = editorSession.v2RayBean
        set(value) { editorSession.v2RayBean = value }
    val proxyEntity: ProxyEntity?
        get() = editorSession.resolve { HubDatabase.proxyDao.getById(it) }
    protected var isSubscription by Delegates.notNull<Boolean>()
    private val saveGate get() = editorSession.saveGate
    private val dirtyState = ProfileEditorDirtyState()

    override fun onCreate(savedInstanceState: Bundle?) {
        val restored = savedInstanceState != null
        val retained = lastCustomNonConfigurationInstance as? ProfileEditorSession
        val canRestore = restored && retained?.canRestore(editorProfileId, DataStore.editingId) == true
        editorSession = if (canRestore) retained!! else ProfileEditorSession(editorProfileId)
        isSubscription = intent.getBooleanExtra(EXTRA_IS_SUBSCRIPTION, false)
        dirtyState.prepare(restored = restored)
        super.onCreate(savedInstanceState)
        if (restored && !canRestore) {
            Toast.makeText(this, getString(R.string.profile_editor_session_lost), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        installBackGuard({ ownsEditorCache() && DataStore.dirty }) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
        }
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.profile_config)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        if (!restored) {
            val editingId = editorProfileId
            DataStore.editingId = editingId
            runOnDefaultDispatcher {
                if (isFinishing || isDestroyed || DataStore.editingId != editingId) return@runOnDefaultDispatcher
                if (editingId == 0L) {
                    DataStore.editingGroup = DataStore.selectedGroupForImport()
                    createEntity().applyDefaultValues().init()
                } else {
                    if (proxyEntity == null) {
                        onMainDispatcher {
                            finish()
                        }
                        return@runOnDefaultDispatcher
                    }
                    DataStore.editingGroup = proxyEntity!!.groupId
                    (proxyEntity!!.requireBean() as T).init()
                }

                onMainDispatcher {
                    if (isFinishing || isDestroyed || DataStore.editingId != editingId) return@onMainDispatcher
                    editorSession.markReady()
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.settings, MyPreferenceFragmentCompat())
                        .commit()
                }
            }


        }

    }

    @Suppress("DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any? =
        editorSession.takeIf { it.ready }

    open suspend fun saveAndExit() {
        try {
            saveGate.run {
                val editingId = editorProfileId
                if (!ownsEditorCache()) throw ProfileEditConflict()
                if (editingId == 0L) {
                    val editingGroup = DataStore.editingGroup
                    ProfileManager.createProfile(editingGroup, createEntity().apply { serialize() })
                } else {
                    val profile = proxyEntity
                    if (profile == null) {
                        finish()
                        return@run
                    }
                    val baseline = editorSession.baseline ?: throw ProfileEditConflict()
                    if (baseline.id != editingId) throw ProfileEditConflict()
                    if (profile.id == DataStore.selectedProxy) {
                        NieFiggerHub.stopService()
                    }
                    val edited = (profile.requireBean() as T).apply { serialize() }
                    ProfileManager.saveEditedProfile(baseline, edited)
                }
                finish()
            }
        } catch (e: ProfileEditConflict) {
            showEditConflict(e)
        } catch (e: IllegalArgumentException) {
            onMainDispatcher {
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this@ProfileSettingsActivity)
                        .setMessage(when (e) {
                            is com.niefigger.hub.database.AutoSelectTopologyConflict -> R.string.auto_select_topology_conflict
                            is com.niefigger.hub.config.wireguard.proton.HandshakeIssue ->
                                com.niefigger.hub.config.wireguard.proton.HandshakeIssue.messageId(e.code)
                            else -> R.string.profile_invalid_definition
                        })
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }
    }

    internal fun canEditDraft(): Boolean =
        ownsEditorCache() && !saveGate.isClaimed && !isFinishing && !isDestroyed

    internal fun ownsEditorCache(): Boolean =
        editorSession.ready && ProfileEditorActionPolicy.ownsCache(editorProfileId, DataStore.editingId)

    private suspend fun deleteProfileAndExit(confirmed: ProfileIdArg) {
        try {
            saveGate.run {
                if (!ownsEditorCache() || confirmed.profileId != editorProfileId || editorProfileId == 0L)
                    throw ProfileEditConflict()
                val current = HubDatabase.proxyDao.getById(editorProfileId)
                if (!ProfileEditorActionPolicy.matchesDeleteTarget(
                        editorProfileId, DataStore.editingId, confirmed.profileId, confirmed.groupId,
                        current?.id, current?.groupId,
                    )) throw ProfileEditConflict()
                ProfileManager.deleteEditedProfile(confirmed.groupId, confirmed.profileId)
                onMainDispatcher { if (!isFinishing) finish() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ProfileEditConflict) {
            showEditConflict(e)
        } catch (e: Exception) {
            onMainDispatcher {
                if (!isFinishing && !isDestroyed)
                    MaterialAlertDialogBuilder(this@ProfileSettingsActivity)
                        .setMessage(e.message ?: getString(R.string.profile_delete_failed))
                        .setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    private fun beginJsonEdit(kind: ProfileJsonEditRequest.Kind): ProfileJsonEditRequest? {
        if (!ownsEditorCache() || editorSession.jsonRequest != null) return null
        val bean = proxyEntity?.requireBean() ?: return null
        val initial = when (kind) {
            ProfileJsonEditRequest.Kind.CONFIG -> bean.customConfigJson
            ProfileJsonEditRequest.Kind.OUTBOUND -> bean.customOutboundJson
        }
        return ProfileJsonEditRequest.open(kind, initial.orEmpty()).also { editorSession.jsonRequest = it }
    }

    private fun finishJsonEdit(kind: ProfileJsonEditRequest.Kind, token: String?, ok: Boolean) {
        val request = editorSession.jsonRequest ?: return
        if (request.kind != kind || (ok && request.token != token)) return
        editorSession.jsonRequest = null
        ProfileJsonEditRequest.release(request)
        if (!ownsEditorCache()) return
        val bean = proxyEntity?.requireBean() ?: return
        if (request.applyResult(token, ok, bean)) DataStore.dirty = true
    }

    private suspend fun showEditConflict(e: ProfileEditConflict) {
        onMainDispatcher {
            if (!isFinishing && !isDestroyed) {
                MaterialAlertDialogBuilder(this@ProfileSettingsActivity)
                    .setTitle(R.string.error_title)
                    .setMessage(e.message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private suspend fun moveProfileAndExit(sourceGroupId: Long, targetGroupId: Long) {
        try {
            saveGate.run {
                if (editorProfileId == 0L || !ownsEditorCache())
                    throw ProfileEditConflict()
                ProfileManager.moveEditedProfile(editorProfileId, sourceGroupId, targetGroupId)
                GroupManager.postUpdate(sourceGroupId) // reload
                GroupManager.postUpdate(targetGroupId)
                if (DataStore.editingId == editorProfileId)
                    DataStore.editingGroup = targetGroupId // post switch animation
                runOnMainDispatcher { finish() }
            }
        } catch (e: ProfileEditConflict) {
            showEditConflict(e)
        } catch (e: com.niefigger.hub.config.wireguard.proton.HandshakeIssue) {
            onMainDispatcher {
                if (!isFinishing && !isDestroyed) MaterialAlertDialogBuilder(this@ProfileSettingsActivity)
                    .setMessage(R.string.hd_group).setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    val child: MyPreferenceFragmentCompat
        get() = supportFragmentManager.findFragmentById(R.id.settings) as MyPreferenceFragmentCompat

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.profile_config_menu, menu)
        menu.findItem(R.id.action_move)?.apply {
            if (ownsEditorCache() && ProfileEditorMenuPolicy.canMove(
                    editingId = { editorProfileId },
                    isBasicEditingGroup = { proxyEntity?.let { HubDatabase.groupDao.getById(it.groupId)?.type == GroupType.BASIC } == true },
                    basicGroupCount = { HubDatabase.groupDao.allGroups().filter { it.type == GroupType.BASIC }.size },
                )
            ) isVisible = true
        }
        menu.findItem(R.id.action_create_shortcut)?.apply {
            if (ownsEditorCache() && editorProfileId != 0L) {
                isVisible = true // not new profile
            }
        }
        // shared menu item
        menu.findItem(R.id.action_custom_outbound_json)?.isVisible = true
        menu.findItem(R.id.action_custom_config_json)?.isVisible = true
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        if (item.itemId == android.R.id.home) onSupportNavigateUp()
        else (supportFragmentManager.findFragmentById(R.id.settings) as? MyPreferenceFragmentCompat)
            ?.onOptionsItemSelected(item) ?: false


    override fun onSupportNavigateUp(): Boolean = super.onSupportNavigateUp()

    override fun onDestroy() {
        dirtyState.destroy { DataStore.profileCacheStore.unregisterChangeListener(this) }
        super.onDestroy()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (store === DataStore.profileCacheStore &&
            dirtyState.shouldMarkDirty(key == Key.PROFILE_DIRTY, ::ownsEditorCache)) {
            DataStore.dirty = true
        }
    }

    abstract fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    )

    open fun PreferenceFragmentCompat.viewCreated(view: View, savedInstanceState: Bundle?) {
    }

    open fun PreferenceFragmentCompat.displayPreferenceDialog(preference: Preference): Boolean {
        return false
    }

    class MyPreferenceFragmentCompat : PreferenceFragmentCompat() {

        var activity: ProfileSettingsActivity<*>? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val host = requireActivity() as ProfileSettingsActivity<*>
            if (!host.ownsEditorCache()) return
            preferenceManager.preferenceDataStore = DataStore.profileCacheStore
            try {
                activity = host.apply {
                    createPreferences(savedInstanceState, rootKey)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    NieFiggerHub.application,
                    getString(R.string.profile_preferences_load_failed),
                    Toast.LENGTH_SHORT
                ).show()
                Logs.e(e)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            if (activity?.ownsEditorCache() != true) return

            ViewCompat.setOnApplyWindowInsetsListener(listView) { list, insets ->
                // Compose replacements own their own insets; this is only the legacy list.
                list.updatePadding(bottom = insets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
                ).bottom)
                insets
            }

            activity?.apply {
                viewCreated(view, savedInstanceState)
                dirtyState.viewReady(ownsEditorCache(),
                    resetDirty = { DataStore.dirty = false },
                    register = { DataStore.profileCacheStore.registerChangeListener(this) },
                )
            }
        }

        val resultCallbackCustom = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { (code, data) ->
            activity?.finishJsonEdit(ProfileJsonEditRequest.Kind.CONFIG,
                data?.getStringExtra(ProfileJsonEditRequest.EXTRA_TOKEN), code == android.app.Activity.RESULT_OK)
        }

        val resultCallbackCustomOutbound = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { (code, data) ->
            activity?.finishJsonEdit(ProfileJsonEditRequest.Kind.OUTBOUND,
                data?.getStringExtra(ProfileJsonEditRequest.EXTRA_TOKEN), code == android.app.Activity.RESULT_OK)
        }

        @SuppressLint("CheckResult")
        override fun onOptionsItemSelected(item: MenuItem): Boolean {
            val host = activity ?: return false
            if (item.itemId in setOf(R.id.action_delete, R.id.action_apply, R.id.action_custom_outbound_json,
                    R.id.action_custom_config_json, R.id.action_create_shortcut, R.id.action_move) &&
                !host.ownsEditorCache()) {
                runOnDefaultDispatcher { host.showEditConflict(ProfileEditConflict()) }
                return true
            }
            return handleEditorAction(item)
        }

        private fun handleEditorAction(item: MenuItem): Boolean = when (item.itemId) {
            R.id.action_delete -> {
                val host = requireActivity() as ProfileSettingsActivity<*>
                if (host.editorProfileId == 0L) {
                    host.finish()
                } else {
                    val profile = host.proxyEntity
                    if (profile != null) {
                        DeleteConfirmationDialogFragment().apply {
                            arg(ProfileIdArg(profile.id, profile.groupId))
                            key()
                        }.show(parentFragmentManager, null)
                    }
                }
                true
            }

            R.id.action_apply -> {
                val host = activity
                runOnDefaultDispatcher {
                    host?.saveAndExit()
                }
                true
            }

            R.id.action_custom_outbound_json -> {
                val host = activity
                host?.beginJsonEdit(ProfileJsonEditRequest.Kind.OUTBOUND)?.let { request ->
                    try {
                        resultCallbackCustomOutbound.launch(Intent(requireContext(), ConfigEditActivity::class.java).apply {
                            putExtra(ProfileJsonEditRequest.EXTRA_TOKEN, request.token)
                        })
                    } catch (e: Exception) {
                        host.finishJsonEdit(request.kind, request.token, false)
                        throw e
                    }
                }
                true
            }

            R.id.action_custom_config_json -> {
                val host = activity
                host?.beginJsonEdit(ProfileJsonEditRequest.Kind.CONFIG)?.let { request ->
                    try {
                        resultCallbackCustom.launch(Intent(requireContext(), ConfigEditActivity::class.java).apply {
                            putExtra(ProfileJsonEditRequest.EXTRA_TOKEN, request.token)
                        })
                    } catch (e: Exception) {
                        host.finishJsonEdit(request.kind, request.token, false)
                        throw e
                    }
                }
                true
            }

            R.id.action_create_shortcut -> {
                val activity = requireActivity() as ProfileSettingsActivity<*>
                val ent = activity.proxyEntity
                if (ent == null) {
                    runOnDefaultDispatcher { activity.showEditConflict(ProfileEditConflict()) }
                    true
                } else {
                val shortcut = ShortcutInfoCompat.Builder(activity, "shortcut-profile-${ent.id}")
                    .setShortLabel(ent.displayName())
                    .setLongLabel(ent.displayName())
                    .setIcon(
                        IconCompat.createWithResource(
                            activity, R.drawable.ic_qu_shadowsocks_launcher
                        )
                    ).setIntent(Intent(
                        context, QuickToggleShortcut::class.java
                    ).apply {
                        action = Intent.ACTION_MAIN
                        putExtra("profile", ent.id)
                    }).build()
                ShortcutManagerCompat.requestPinShortcut(activity, shortcut, null)
                }
            }

            R.id.action_move -> {
                val activity = requireActivity() as ProfileSettingsActivity<*>
                val view = LinearLayout(context).apply {
                    val ent = activity.proxyEntity!!
                    orientation = LinearLayout.VERTICAL

                    HubDatabase.groupDao.allGroups()
                        .filter { it.type == GroupType.BASIC && it.id != ent.groupId }
                        .forEach { group ->
                            LayoutGroupPickerItemBinding.inflate(layoutInflater, this, true).apply {
                                edit.isVisible = false
                                options.isVisible = false
                                groupName.text = group.displayName()
                                groupUpdate.text = getString(R.string.move)
                                groupUpdate.setOnClickListener {
                                    runOnDefaultDispatcher {
                                        activity.moveProfileAndExit(ent.groupId, group.id)
                                    }
                                }
                            }
                        }
                }
                val scrollView = ScrollView(context).apply {
                    addView(view)
                }
                MaterialAlertDialogBuilder(activity).setView(scrollView).show()
                true
            }

            else -> false
        }

        override fun onDisplayPreferenceDialog(preference: Preference) {
            activity?.apply {
                if (displayPreferenceDialog(preference)) return
            }
            super.onDisplayPreferenceDialog(preference)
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

}