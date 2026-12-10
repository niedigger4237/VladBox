package com.niefigger.hub.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringArrayResource
import com.niefigger.hub.R

@Composable
internal fun serviceModeTitle(mode: String): String {
    val values = stringArrayResource(R.array.service_mode_values)
    val titles = stringArrayResource(R.array.service_modes)
    return titles.getOrNull(values.indexOf(mode)) ?: mode
}
