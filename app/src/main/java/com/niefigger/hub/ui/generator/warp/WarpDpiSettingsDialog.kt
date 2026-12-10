package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.AndroidDpiSettings
import com.niefigger.hub.generator.warp.DpiStrategyCatalog
import com.niefigger.hub.generator.warp.NativeByeDpi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun WarpDpiSettingsDialog(dismiss: () -> Unit) {
    val context = LocalContext.current
    val imported = remember(context) { AndroidDpiSettings.imported(context) }
    val settingsState = remember(context) { mutableStateOf(AndroidDpiSettings.settings(context)) }
    var settings by settingsState
    var saveError by remember { mutableStateOf<String?>(null) }
    var timeout by remember { mutableStateOf(settings.timeout.toString()) }
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<DpiStrategyCatalog.Custom?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var forgetOnSave by remember { mutableStateOf(false) }
    val seconds = timeout.toIntOrNull()?.takeIf { it in 1..120 }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("ByeDPI settings") },
        text = {
            Column(
                Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("General", style = MaterialTheme.typography.titleMedium)
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(
                    timeout, { timeout = it }, label = { Text("Probe timeout (seconds)") },
                    singleLine = true, isError = seconds == null,
                    supportingText = { Text("1–120 seconds. Default: 6.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                StrategyToggle("Remember successful strategy", settings.rememberSuccessful) {
                    settings = settings.copy(rememberSuccessful = it)
                }
                TextButton(onClick = { forgetOnSave = true }, enabled = !forgetOnSave) {
                    Text(if (forgetOnSave) "History will be cleared on save" else "Clear strategy history on save")
                }
                DpiStrategyEditor(settingsState, imported, search, { search = it }, { editing = it })
                TextButton(onClick = { confirmReset = true }) { Text("Reset to defaults") }
            }
        },
        confirmButton = {
            TextButton(enabled = seconds != null, onClick = {
                try {
                    AndroidDpiSettings.save(context, settings.copy(timeout = requireNotNull(seconds)), forgetOnSave)
                    dismiss()
                } catch (_: Exception) {
                    saveError = "Unable to save settings"
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset ByeDPI settings?") },
            text = { Text("This removes custom strategies and restores all defaults when you save.") },
            confirmButton = {
                TextButton(onClick = {
                    settings = DpiStrategyCatalog.Settings()
                    timeout = settings.timeout.toString()
                    forgetOnSave = true
                    search = ""
                    editing = null
                    saveError = null
                    confirmReset = false
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }
    editing?.let { item ->
        key(item.id) {
            CustomStrategyDialog(item, { editing = null }, NativeByeDpi::validate) { updated ->
                val existing = settings.custom.any { it.id == updated.id }
                settings = settings.copy(custom = if (existing) {
                    settings.custom.map { if (it.id == updated.id) updated else it }
                } else settings.custom + updated)
                editing = null
            }
        }
    }
}
