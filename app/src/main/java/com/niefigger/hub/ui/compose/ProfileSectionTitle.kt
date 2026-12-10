package com.niefigger.hub.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.niefigger.hub.R

@Composable
internal fun profileSectionTitle(section: String): String {
    val title = when (section) {
        "General" -> R.string.editor_general
        "Advanced" -> R.string.cat_advanced
        "Security" -> R.string.editor_security
        "Transport" -> R.string.editor_transport
        "Authentication" -> R.string.profile_section_authentication
        "Multiplex" -> R.string.profile_section_multiplex
        "Sessions" -> R.string.profile_section_sessions
        "Interface" -> R.string.profile_section_interface
        "Peers" -> R.string.profile_section_peers
        else -> return section
    }
    return stringResource(title)
}
