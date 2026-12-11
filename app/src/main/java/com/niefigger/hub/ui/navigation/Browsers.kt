package com.niefigger.hub.ui.navigation

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import com.niefigger.hub.R

fun Context.launchCustomTab(link: String) {
    // Match the activity's effective theme, including an explicit AppCompat
    // night-mode override, instead of the system-wide browser theme.
    val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    // Primary is an accent (often light in a dark Material You palette).
    // Use the themed surface, as on the app's own top bars.
    val surface = MaterialColors.getColor(
        this,
        com.google.android.material.R.attr.colorSurface,
        ContextCompat.getColor(this, R.color.niefiger_surface)
    )
    val scheme = if (dark) CustomTabsIntent.COLOR_SCHEME_DARK
        else CustomTabsIntent.COLOR_SCHEME_LIGHT
    val params = CustomTabColorSchemeParams.Builder()
        .setToolbarColor(surface)
        .build()

    CustomTabsIntent.Builder()
        .setColorScheme(scheme)
        .setDefaultColorSchemeParams(params)
        .setColorSchemeParams(scheme, params)
        .build().apply {
            if (intent.resolveActivity(packageManager) != null) {
                launchUrl(this@launchCustomTab, Uri.parse(link))
            }
        }
}
