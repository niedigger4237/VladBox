package com.niefigger.hub.proxy.config

import com.niefigger.hub.fmt.config.ConfigBean

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.ui.profile.ProfileSettingsActivity
import com.niefigger.hub.ui.profile.CustomConfigEditorState

class ConfigSettingActivity :
    ProfileSettingsActivity<ConfigBean>() {

    private val isOutboundOnlyKey = "isOutboundOnly"

    override fun createEntity() = ConfigBean()

    override fun ConfigBean.init() {
        // CustomBean to input
        DataStore.profileCacheStore.putBoolean(isOutboundOnlyKey, type == 1)
        DataStore.profileName = name
        DataStore.serverConfig = config
        customConfigEditorState = CustomConfigEditorState(name.orEmpty(), type == 1, config.orEmpty())
    }

    override fun ConfigBean.serialize() {
        // Use one coherent retained draft instead of mixing independent cache reads.
        val draft = checkNotNull(customConfigEditorState).draft
        type = if (draft.outbound) 1 else 0
        name = draft.name
        config = draft.json
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }

    override fun PreferenceFragmentCompat.viewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        val state = checkNotNull(customConfigEditorState)
        val legacyList = listView
        val parent = legacyList.parent as? android.view.ViewGroup ?: return
        val index = parent.indexOfChild(legacyList)
        val params = legacyList.layoutParams
        val menu = androidx.appcompat.widget.PopupMenu(requireContext(), legacyList).menu
        this@ConfigSettingActivity.onCreateOptionsMenu(menu)
        val actions = (0 until menu.size()).map { menu.getItem(it) }
            .filter { it.isVisible && it.itemId != R.id.action_apply }
            .map { item -> item.title.toString() to { this@ConfigSettingActivity.onOptionsItemSelected(item); Unit } }
        supportActionBar?.hide()
        findViewById<android.view.View>(R.id.appbar)?.visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.settings)?.let { container ->
            container.layoutParams = container.layoutParams.apply { height = android.view.ViewGroup.LayoutParams.MATCH_PARENT }
        }
        parent.removeView(legacyList)
        val host = androidx.compose.ui.platform.ComposeView(requireContext())
        host.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        parent.addView(host, index, params)
        host.setContent {
            com.niefigger.hub.ui.compose.HubTheme {
                com.niefigger.hub.ui.compose.CustomConfigProfileScreen(
                    state = state,
                    onEdit = { edit ->
                        if (ownsEditorCache()) {
                            val previous = state.draft
                            if (state.edit()) {
                                val next = state.draft
                                if (previous.name != next.name) DataStore.profileName = next.name
                                if (previous.outbound != next.outbound)
                                    DataStore.profileCacheStore.putBoolean(isOutboundOnlyKey, next.outbound)
                                if (previous.json != next.json) DataStore.serverConfig = next.json
                                DataStore.dirty = true
                            }
                        }
                    },
                    onSave = { com.niefigger.hub.util.coroutines.runOnDefaultDispatcher { saveAndExit() } },
                    onClose = { this@ConfigSettingActivity.onBackPressedDispatcher.onBackPressed() },
                    menuItems = actions
                )
            }
        }
    }
}
