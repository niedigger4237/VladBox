package com.niefigger.hub.ui.compose

import android.app.Application
import android.content.res.Configuration
import com.niefigger.hub.R
import com.niefigger.hub.ui.SettingsFragment
import java.util.Locale
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceManager
import androidx.preference.ListPreference
import androidx.preference.SwitchPreference
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.ui.generator.common.GeneratorPreferences
import com.niefigger.hub.ui.generator.common.GeneratorPreferenceStore
import com.niefigger.hub.ui.generator.proton.ProtonScreenState
import com.niefigger.hub.ui.generator.warp.WarpViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GeneratorSettingsPreferencesTest {
    @Test fun toolsOriginIsFragmentScopedAndRestoresWithoutSavingAnyGeneratorData() {
        for (origin in listOf(R.id.nav_warp, R.id.nav_proton)) {
            val target = SettingsFragment.forGenerator(origin)
            val args = android.os.Bundle(target.requireArguments())
            assertEquals(1, args.size())
            assertEquals(origin, target.generatorOrigin)
            assertEquals(origin, SettingsFragment().apply { arguments = args }.generatorOrigin)
            assertNull(SettingsFragment().generatorOrigin)
        }
        assertThrows(IllegalArgumentException::class.java) { SettingsFragment.forGenerator(R.id.nav_tools) }
    }

    @Test fun toolsAndManualUseTheMergedEnglishAndRussianResourcesInBothThemes() {
        val app = RuntimeEnvironment.getApplication()
        for (locale in listOf("en", "ru")) for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration(app.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(locale))
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            }
            val context = ContextThemeWrapper(app.createConfigurationContext(config), androidx.appcompat.R.style.Theme_AppCompat)
            val title = context.getString(R.string.generator_tools_settings)
            val manual = context.getString(R.string.generator_tool_unverified)
            assertEquals(if (locale == "ru") "Инструменты" else "Tools", title)
            assertEquals(if (locale == "ru") "Ручной режим" else "Manual", manual)
            assertNotEquals(manual, context.getString(R.string.generator_proton_masque_unverified))
            assertNotEquals(manual, context.getString(R.string.generator_tool_first))
            assertNotNull(context.getDrawable(R.drawable.ic_action_settings))
        }
    }

    @Test fun dataStoreAttachmentPreservesDefaultsAndSavedChoices() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("generator_preferences_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val context = ContextThemeWrapper(app, androidx.appcompat.R.style.Theme_AppCompat)
        val store = GeneratorPreferenceStore(context)
        val warp = WarpViewModel({ error("No assets required") }, CoroutineScope(Dispatchers.Unconfined))
        val proton = ProtonScreenState(ProtonConfExporter.Options(), chainProbe = { 1 })
        fun screen() = PreferenceManager(context).apply {
            // Mirrors the real settings manager's non-null data store.
            preferenceDataStore = object : PreferenceDataStore() {
                override fun putString(key: String, value: String?) = error("Unexpected global write")
                override fun putBoolean(key: String, value: Boolean) = error("Unexpected global write")
            }
        }.createPreferenceScreen(context).also { addGeneratorPreferences(it, context, warp, proton) {} }
        val defaults = screen()
        assertEquals("AUTO", defaults.findPreference<ListPreference>("toolWgRegistration")!!.value)
        assertEquals("ADAPTIVE", defaults.findPreference<ListPreference>("toolAwgMode")!!.value)
        assertTrue(defaults.findPreference<SwitchPreference>("toolVerifyChain")!!.isChecked)
        assertTrue(defaults.findPreference<SwitchPreference>("toolAutoAwg")!!.isChecked)
        assertTrue(defaults.findPreference<SwitchPreference>("toolReuseAwg")!!.isChecked)
        assertFalse(defaults.findPreference<SwitchPreference>("toolLocalProxy")!!.isChecked)

        val compatibility = defaults.findPreference<SwitchPreference>("toolWarpHttp1")!!
        assertTrue(compatibility.isChecked)
        assertTrue(compatibility.callChangeListener(false))
        assertFalse(GeneratorPreferenceStore(context).read().warpHttp1Only)
        assertFalse(screen().findPreference<SwitchPreference>("toolWarpHttp1")!!.isChecked)

        val selected = GeneratorPreferences(wg = GeneratorPreferences.Registration.DIRECT,
            masque = GeneratorPreferences.Registration.LOCAL_PROXY, verify = false,
            proxy = true, auto = false, mode = ProtonAwgSelection.Mode.LOWEST_LATENCY, reuse = false)
        assertTrue(store.save(selected))
        val restored = screen()
        assertEquals("DIRECT", restored.findPreference<ListPreference>("toolWgRegistration")!!.value)
        assertEquals("LOCAL_PROXY", restored.findPreference<ListPreference>("toolMasqueRegistration")!!.value)
        assertEquals("LOWEST_LATENCY", restored.findPreference<ListPreference>("toolAwgMode")!!.value)
        assertFalse(restored.findPreference<SwitchPreference>("toolVerifyChain")!!.isChecked)
        assertTrue(restored.findPreference<SwitchPreference>("toolLocalProxy")!!.isChecked)
        assertFalse(restored.findPreference<SwitchPreference>("toolAutoAwg")!!.isChecked)
        assertFalse(restored.findPreference<SwitchPreference>("toolReuseAwg")!!.isChecked)
        assertTrue(restored.findPreference<SwitchPreference>("toolVerifyChain")!!.callChangeListener(true))
        assertEquals(selected.copy(verify = true), store.read())
        assertTrue(proton.verifyChain)
        assertTrue(store.saveRememberAccount(false, true))
        assertTrue(store.saveRememberAccount(true, false))
        assertEquals(true, GeneratorPreferenceStore(context).rememberAccount(false))
        assertEquals(false, GeneratorPreferenceStore(context).rememberAccount(true))
        assertEquals(selected.copy(verify = true), store.read())
        warp.dispose()
    }
}
