package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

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
        title = { Text(stringResource(R.string.generator_095)) },
        text = {
            Column(
                Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.generator_110), style = MaterialTheme.typography.titleMedium)
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(
                    timeout, { timeout = it }, label = { Text(stringResource(R.string.generator_111)) },
                    singleLine = true, isError = seconds == null,
                    supportingText = { Text(stringResource(R.string.generator_112)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                StrategyToggle(stringResource(R.string.generator_113), settings.rememberSuccessful) {
                    settings = settings.copy(rememberSuccessful = it)
                }
                TextButton(onClick = { forgetOnSave = true }, enabled = !forgetOnSave) {
                    Text(if (forgetOnSave) stringResource(R.string.generator_114) else stringResource(R.string.generator_115))
                }
                DpiStrategyEditor(settingsState, imported, search, { search = it }, { editing = it })
                TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.generator_006)) }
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
            }) { Text(stringResource(R.string.generator_064)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.generator_050)) } }
    )
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.generator_116)) },
            text = { Text(stringResource(R.string.generator_117)) },
            confirmButton = {
                TextButton(onClick = {
                    settings = DpiStrategyCatalog.Settings()
                    timeout = settings.timeout.toString()
                    forgetOnSave = true
                    search = ""
                    editing = null
                    saveError = null
                    confirmReset = false
                }) { Text(stringResource(R.string.generator_118)) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.generator_050)) } }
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
