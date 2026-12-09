package com.niefigger.hub.ui.preferences

import androidx.preference.Preference

fun Preference.remove() = parent!!.removePreference(this)
