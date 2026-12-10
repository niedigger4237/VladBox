package com.niefigger.hub.ui.preferences

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.ListPreference
import com.niefigger.hub.R

/** UI language is an Android app locale, not a tunnel or backup setting. */
internal object AppLanguagePreference {
    const val KEY = "appLanguage"

    /** Configure before PreferenceGroup.addPreference dispatches the initial value. */
    fun configure(preference: ListPreference) {
        preference.isPersistent = false
        preference.setEntries(R.array.app_language_entries)
        preference.setEntryValues(R.array.app_language_values)
        preference.setDefaultValue("")
        preference.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    }

    fun bind(preference: ListPreference) {
        configure(preference)
        val locales = AppCompatDelegate.getApplicationLocales()
        preference.value = if (locales.isEmpty) "" else locales[0]?.language?.takeIf { it == "ru" || it == "en" } ?: ""
        preference.setOnPreferenceChangeListener { _, value ->
            val tag = value as? String
            if (tag != null && tag in setOf("", "ru", "en")) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                true
            } else false
        }
    }
}
