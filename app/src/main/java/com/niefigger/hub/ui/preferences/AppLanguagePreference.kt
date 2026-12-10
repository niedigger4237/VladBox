package com.niefigger.hub.ui.preferences

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.ListPreference
import com.niefigger.hub.R

/** UI language is an Android app locale, not a tunnel or backup setting. */
internal object AppLanguagePreference {
    const val KEY = "appLanguage"

    fun bind(preference: ListPreference) {
        preference.isPersistent = false
        preference.entries = arrayOf(
            preference.context.getString(R.string.app_language_system),
            preference.context.getString(R.string.app_language_ru),
            preference.context.getString(R.string.app_language_en),
        )
        preference.entryValues = arrayOf("", "ru", "en")
        preference.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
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
