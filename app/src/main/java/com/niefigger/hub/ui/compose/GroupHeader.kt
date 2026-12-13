package com.niefigger.hub.ui.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.view.GravityCompat
import com.niefigger.hub.R
import com.niefigger.hub.ui.GroupFragment

fun installGroupHeader(fragment: GroupFragment, host: ComposeView) {
    host.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    host.setContent {
        HubTheme {
            var preferences by remember { mutableStateOf(false) }
            if (preferences) SelectionPreferences(fragment::refreshSelectionSettings) { preferences = false }
            HubTopAppBar(
                title = stringResource(R.string.menu_group),
                onNavigation = { fragment.activity.binding.drawerLayout.openDrawer(GravityCompat.START) },
                content = {
                    IconButton(onClick = { fragment.onGroupAction(R.id.action_new_group) }) {
                        Icon(painterResource(R.drawable.ic_preview_add), "New group")
                    }
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { expanded = true }) {
                            Icon(painterResource(R.drawable.ic_baseline_more_vert_24), "More options")
                        }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.as_sub_mode)) },
                                onClick = { expanded = false; preferences = true })
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.update_all_subscription)) },
                                onClick = {
                                    expanded = false
                                    fragment.onGroupAction(R.id.action_update_all)
                                }
                            )
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun SelectionPreferences(updated: () -> Unit, close: () -> Unit) {
    val defaults = remember { com.niefigger.hub.database.SelectionDefaults.read() }
    var mode by remember { mutableIntStateOf(defaults.mode) }
    var clean by remember { mutableStateOf(defaults.clean) }
    val labels = androidx.compose.ui.res.stringArrayResource(R.array.as_sub_modes)
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.as_sub_mode)) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text(stringResource(R.string.as_sub_hint))
                for (choice in 1..3) TextButton(onClick = { mode = choice }) {
                    RadioButton(selected = mode == choice, onClick = null)
                    Text("  " + labels[choice])
                }
                Text(stringResource(R.string.as_sub_remove))
                Switch(checked = clean, onCheckedChange = { clean = it })
            }
        },
        confirmButton = { TextButton(onClick = { defaults.copy(mode = mode, clean = clean).save(); updated(); close() }) {
            Text(stringResource(android.R.string.ok))
        } }, dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } })
}
