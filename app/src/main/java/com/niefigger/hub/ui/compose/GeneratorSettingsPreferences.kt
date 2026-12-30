package com.niefigger.hub.ui.compose

import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceCategory
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreference
import androidx.preference.ListPreference
import com.niefigger.hub.R
import com.niefigger.hub.ui.SimpleMenuPreference
import com.niefigger.hub.ui.generator.common.GeneratorPreferences
import com.niefigger.hub.ui.generator.common.GeneratorPreferenceStore
import com.niefigger.hub.ui.generator.proton.ProtonScreenState
import com.niefigger.hub.ui.generator.warp.WarpViewModel
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection

/** Native settings category; its preferences deliberately do not write service settings. */
internal fun addGeneratorPreferences(screen: PreferenceScreen, context: Context,
                                     warp: WarpViewModel, proton: ProtonScreenState,
                                     openDpi: () -> Unit) {
    val store = GeneratorPreferenceStore(context)
    var preferences = store.read()
    val group = PreferenceCategory(context).apply { setTitle(R.string.generator_tools_settings) }
    screen.addPreference(group)
    fun update(next: GeneratorPreferences, isWarp: Boolean): Boolean {
        if (isWarp && (warp.state.value.busy || warp.state.value.resetRequested) ||
            !isWarp && (proton.busy || proton.resetRequested)) {
            Toast.makeText(context, R.string.generator_tool_busy, Toast.LENGTH_SHORT).show()
            return false
        }
        if (!store.save(next)) {
            Toast.makeText(context, R.string.generator_tool_save_failed, Toast.LENGTH_SHORT).show()
            return false
        }
        val previous = preferences
        preferences = next.normalized()
        // Preserve editor-specific choices when a different preference changes.
        if (isWarp) warp.applyRegistrationDefaults(preferences, previous)
        else proton.applyPreferences(preferences, previous)
        return true
    }
    fun list(keyName: String, titleId: Int, choices: List<String>, labels: List<Int>, selected: String,
             isWarp: Boolean, change: (String) -> GeneratorPreferences) {
        val item = SimpleMenuPreference(context).apply {
            key = keyName
            isPersistent = false
            setTitle(titleId)
            entries = labels.map { context.getString(it) }.toTypedArray()
            entryValues = choices.toTypedArray()
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setDefaultValue(selected)
            setOnPreferenceChangeListener { _, proposed ->
                val name = proposed as? String
                name != null && name in choices && update(change(name), isWarp)
            }
        }
        group.addPreference(item)
        // PreferenceDataStore attachment dispatches an initial value even for
        // nonpersistent items. Hydrate only after attachment.
        item.value = selected
    }
    fun toggle(keyName: String, titleId: Int, selected: Boolean,
               isWarp: Boolean = false, hint: Int? = null, change: (Boolean) -> GeneratorPreferences) {
        val item = SwitchPreference(context).apply {
            key = keyName
            isPersistent = false
            setTitle(titleId)
            if (hint != null) setSummary(hint)
            setDefaultValue(selected)
            setOnPreferenceChangeListener { _, proposed ->
                proposed is Boolean && update(change(proposed), isWarp)
            }
        }
        group.addPreference(item)
        item.isChecked = selected
    }
    val routes = GeneratorPreferences.Registration.entries
    val labels = listOf(R.string.generator_tool_auto, R.string.generator_tool_direct,
        R.string.generator_tool_proxy, R.string.generator_tool_byedpi)
    list("toolWgRegistration", R.string.generator_tool_wg_api, routes.map { it.name }, labels,
        preferences.wg.name, true) { preferences.copy(wg = GeneratorPreferences.Registration.valueOf(it)) }
    list("toolMasqueRegistration", R.string.generator_tool_masque_api, routes.take(3).map { it.name },
        labels.take(3), preferences.masque.name, true) { preferences.copy(masque = GeneratorPreferences.Registration.valueOf(it)) }
    toggle("toolWarpHttp1", R.string.generator_tool_warp_http1, preferences.warpHttp1Only,
        isWarp = true, hint = R.string.generator_tool_warp_http1_hint) { preferences.copy(warpHttp1Only = it) }
    fun accountToggle(keyName: String, titleId: Int, protocol: WarpViewModel.Protocol) {
        val item = SwitchPreference(context).apply {
            key = keyName
            isPersistent = false
            setTitle(titleId)
            setSummary(R.string.generator_warp_remember_hint)
            isEnabled = warp.supportsAccountStorage(protocol)
            setDefaultValue(warp.remembersAccount(protocol))
            setOnPreferenceChangeListener { _, proposed ->
                if (warp.state.value.busy || warp.state.value.resetRequested) {
                    Toast.makeText(context, R.string.generator_tool_busy, Toast.LENGTH_SHORT).show()
                    false
                } else if (proposed is Boolean && warp.rememberAccountFor(protocol, proposed)) true
                else {
                    Toast.makeText(context, R.string.generator_tool_save_failed, Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }
        group.addPreference(item)
        item.isChecked = warp.remembersAccount(protocol)
    }
    accountToggle("toolRememberWg", R.string.generator_tool_remember_wg, WarpViewModel.Protocol.WIREGUARD)
    accountToggle("toolRememberMasque", R.string.generator_tool_remember_masque, WarpViewModel.Protocol.MASQUE)
    group.addPreference(Preference(context).apply {
        key = "toolByeDpi"
        isPersistent = false
        setTitle(R.string.generator_byedpi_settings)
        setOnPreferenceClickListener {
            if (warp.state.value.busy || warp.state.value.resetRequested || proton.busy || proton.resetRequested)
                Toast.makeText(context, R.string.generator_tool_busy, Toast.LENGTH_SHORT).show()
            else openDpi()
            true
        }
    })
    toggle("toolVerifyChain", R.string.generator_proton_verify_chain, preferences.verify) { preferences.copy(verify = it) }
    toggle("toolLocalProxy", R.string.generator_proton_masque_proxy, preferences.proxy) { preferences.copy(proxy = it) }
    toggle("toolAutoAwg", R.string.generator_proton_awg_auto, preferences.auto) { preferences.copy(auto = it) }
    list("toolAwgMode", R.string.generator_tool_awg_mode, ProtonAwgSelection.Mode.entries.map { it.name },
        listOf(R.string.generator_tool_adaptive, R.string.generator_tool_first, R.string.generator_tool_full),
        preferences.mode.name, false) { preferences.copy(mode = ProtonAwgSelection.Mode.valueOf(it)) }
    toggle("toolReuseAwg", R.string.generator_proton_awg_reuse, preferences.reuse) { preferences.copy(reuse = it) }
}
