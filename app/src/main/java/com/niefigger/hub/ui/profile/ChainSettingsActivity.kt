package com.niefigger.hub.ui.profile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.util.coroutines.onMainDispatcher
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.ui.ProfileSelectActivity
import com.niefigger.hub.ui.compose.*

class ChainSettingsActivity : ProfileSettingsActivity<ChainBean>() {
    override fun createEntity() = ChainBean()
    private val draft get() = chainEditorState

    override fun ChainBean.init() {
        DataStore.profileName = name
        DataStore.serverProtocol = proxies.joinToString(",")
    }
    override fun ChainBean.serialize() {
        name = DataStore.profileName
        proxies = draft.idsForSave()
        initializeDefaultValues()
    }
    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }
    private fun allowed(profile: ProxyEntity, ancestors: Set<Long>): Boolean {
        if (profile.id in ancestors) return false
        val ids = profile.chainBean?.proxies ?: return true
        val children = ProfileManager.getProfiles(ids)
        return ids.isNotEmpty() && children.size == ids.distinct().size && children.all { allowed(it, ancestors + profile.id) }
    }
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!ownsEditorCache()) return@registerForActivityResult
        val state = draft
        val pick = state.currentPick() ?: return@registerForActivityResult
        if (result.resultCode != Activity.RESULT_OK) {
            state.cancelPick(pick)
            return@registerForActivityResult
        }
        val id = result.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0) ?: 0
        runOnDefaultDispatcher {
            val profile = ProfileManager.getProfile(id)
            val autoConflict = profile != null && com.niefigger.hub.database.AutoSelectTopologyPolicy.containsAutoSelect(
                listOf(profile.id), ProfileManager::getProfile)
            val hd = profile != null && com.niefigger.hub.database.AutoSelectTopologyPolicy.containsHandshake(
                listOf(profile.id), ProfileManager::getProfile)
            val valid = profile != null && !hd && !autoConflict && allowed(profile, setOf(editorProfileId))
            onMainDispatcher {
                if (!ownsEditorCache()) {
                    state.cancelPick(pick)
                    return@onMainDispatcher
                }
                if (!valid || profile == null) {
                    state.cancelPick(pick)
                    if (profile != null && !isFinishing && !isDestroyed)
                        MaterialAlertDialogBuilder(this@ChainSettingsActivity)
                            .setMessage(if (hd) R.string.hd_group else if (autoConflict) R.string.auto_select_topology_conflict else R.string.circular_reference_sum)
                            .setPositiveButton(android.R.string.ok, null).show()
                } else if (state.applyPick(pick, profile)) {
                    DataStore.dirty = true
                }
            }
        }
    }
    override fun PreferenceFragmentCompat.viewCreated(view: View, savedInstanceState: Bundle?) {
        val legacy = listView
        val menu = androidx.appcompat.widget.PopupMenu(requireContext(), legacy).menu
        this@ChainSettingsActivity.onCreateOptionsMenu(menu)
        val actions = (0 until menu.size()).map { menu.getItem(it) }
            .filter { it.isVisible && it.itemId != R.id.action_apply }
            .map { item -> item.title.toString() to { this@ChainSettingsActivity.onOptionsItemSelected(item); Unit } }
        val parent = legacy.parent as? android.view.ViewGroup ?: return
        val index = parent.indexOfChild(legacy)
        val params = legacy.layoutParams
        supportActionBar?.hide()
        findViewById<View>(R.id.appbar)?.visibility = View.GONE
        parent.removeView(legacy)
        val host = ComposeView(requireContext())
        host.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        parent.addView(host,index,params)
        host.setContent {
            ProfileEditorTheme {
                ChainProfileScreen(draft.profiles, draft.loaded, draft.missingIds, actions,
                    onDiscardMissing = { if (ownsEditorCache() && draft.discardMissing()) DataStore.dirty = true },
                    onRestore = { i, entry -> if (ownsEditorCache() && draft.restore(i, entry)) DataStore.dirty = true },
                    onSave = { runOnDefaultDispatcher { saveAndExit() } },
                    onClose = { this@ChainSettingsActivity.onBackPressedDispatcher.onBackPressed() },
                    onPick = { i ->
                        if (ownsEditorCache()) {
                            draft.beginPick(i)?.let { pick ->
                                try {
                                    picker.launch(Intent(this@ChainSettingsActivity, ProfileSelectActivity::class.java).apply {
                                        draft.profiles.getOrNull(i)?.let { putExtra(ProfileSelectActivity.EXTRA_SELECTED, it.profile) }
                                    })
                                } catch (e: Exception) {
                                    draft.cancelPick(pick)
                                    throw e
                                }
                            }
                        }
                    },
                    onMove = { from, to -> if (ownsEditorCache() && draft.move(from, to)) DataStore.dirty = true },
                    onRemove = { i -> if (ownsEditorCache() && draft.remove(i)) DataStore.dirty = true },
                )
            }
        }
        val state = draft
        if (!state.loaded) {
            val ids = DataStore.serverProtocol.split(",").mapNotNull { it.toLongOrNull() }
            runOnDefaultDispatcher {
                val found = ProfileManager.getProfiles(ids).associateBy { it.id }
                onMainDispatcher {
                    if (ownsEditorCache()) state.load(ids, found)
                }
            }
        }
    }
}
