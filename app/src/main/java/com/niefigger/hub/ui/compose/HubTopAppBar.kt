package com.niefigger.hub.ui.compose

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import com.niefigger.hub.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HubTopAppBar(
    title: String,
    subtitle: String? = null,
    onNavigation: () -> Unit,
    onAdd: (() -> Unit)? = null,
    addLabel: String = "",
    onBack: (() -> Unit)? = null,
    onReset: (() -> Unit)? = null,
    resetLabel: String = "",
    content: @Composable RowScope.() -> Unit = {}
) {
    var expanded by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack ?: onNavigation) {
                Icon(painterResource(if (onBack != null) R.drawable.baseline_arrow_back_24 else R.drawable.ic_navigation_menu), if (onBack != null) stringResource(R.string.sc_ui_back) else stringResource(R.string.ui_open_navigation_menu))
            }
        },
        windowInsets = TopAppBarDefaults.windowInsets,
        actions = {
            content()
            if (onAdd != null) FilledTonalIconButton(onClick = onAdd) {
                Icon(painterResource(R.drawable.ic_material_route_24), addLabel)
            }
            if (onReset != null) {
                Box {
                    IconButton(onClick = { expanded = true }) {
                        Icon(painterResource(R.drawable.ic_baseline_more_vert_24), stringResource(R.string.ui_more_options))
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text(resetLabel) }, onClick = { expanded = false; onReset() })
                    }
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
            actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    )
}

@Composable
internal fun GeneratorToolsAction(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_action_settings), stringResource(R.string.generator_tools_settings))
    }
}

/** Hide the legacy app bar in the owning screen before mounting a Compose top bar.
 * Keep the old view attached for existing binding and menu callbacks.
 */
fun hideLegacyTopAppBar(screenRoot: android.view.View) {
    screenRoot.findViewById<android.view.View>(R.id.appbar)?.visibility = android.view.View.GONE
}
