package com.niefigger.hub.ui.compose

import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceCategory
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
                                     warp: WarpViewModel, proton: ProtonScreenState) {
    val store = GeneratorPreferenceStore(context)
    var value = store.read()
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
        value = next.normalized()
        if (isWarp) warp.applyRegistrationDefaults(value) else proton.applyPreferences(value)
        return true
    }
    fun list(keyName: String, titleId: Int, choices: List<String>, labels: List<Int>, selected: String,
             isWarp: Boolean, change: (String) -> GeneratorPreferences) {
        group.addPreference(SimpleMenuPreference(context).apply {
            key = keyName
            isPersistent = false
            setTitle(titleId)
            entries = labels.map { context.getString(it) }.toTypedArray()
            entryValues = choices.toTypedArray()
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            value = selected
            setOnPreferenceChangeListener { _, proposed ->
                val name = proposed as? String
                name != null && name in choices && update(change(name), isWarp)
            }
        })
    }
    fun toggle(keyName: String, titleId: Int, selected: Boolean, change: (Boolean) -> GeneratorPreferences) {
        group.addPreference(SwitchPreference(context).apply {
            key = keyName
            isPersistent = false
            setTitle(titleId)
            isChecked = selected
            setOnPreferenceChangeListener { _, proposed ->
                proposed is Boolean && update(change(proposed), false)
            }
        })
    }
    val routes = GeneratorPreferences.Registration.entries
    val labels = listOf(R.string.generator_tool_auto, R.string.generator_tool_direct,
        R.string.generator_tool_proxy, R.string.generator_tool_byedpi)
    list("toolWgRegistration", R.string.generator_tool_wg_api, routes.map { it.name }, labels,
        value.wg.name, true) { value.copy(wg = GeneratorPreferences.Registration.valueOf(it)) }
    list("toolMasqueRegistration", R.string.generator_tool_masque_api, routes.take(3).map { it.name },
        labels.take(3), value.masque.name, true) { value.copy(masque = GeneratorPreferences.Registration.valueOf(it)) }
    toggle("toolVerifyChain", R.string.generator_proton_verify_chain, value.verify) { value.copy(verify = it) }
    toggle("toolLocalProxy", R.string.generator_proton_masque_proxy, value.proxy) { value.copy(proxy = it) }
    toggle("toolAutoAwg", R.string.generator_proton_awg_auto, value.auto) { value.copy(auto = it) }
    list("toolAwgMode", R.string.generator_tool_awg_mode, ProtonAwgSelection.Mode.entries.map { it.name },
        listOf(R.string.generator_tool_adaptive, R.string.generator_tool_first, R.string.generator_tool_full),
        value.mode.name, false) { value.copy(mode = ProtonAwgSelection.Mode.valueOf(it)) }
    toggle("toolReuseAwg", R.string.generator_proton_awg_reuse, value.reuse) { value.copy(reuse = it) }
}
