package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import com.niefigger.hub.generator.warp.DpiStrategyCatalog
import com.niefigger.hub.generator.warp.DpiStrategySelector
import com.niefigger.hub.generator.warp.DpiStrategyArguments
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
internal fun DpiStrategyEditor(
    state: MutableState<DpiStrategyCatalog.Settings>,
    imported: List<DpiStrategySelector.Strategy>,
    search: String,
    onSearch: (String) -> Unit,
    onEdit: (DpiStrategyCatalog.Custom) -> Unit
) {
    var settings by state
    OutlinedTextField(
        search, onSearch, label = { Text(stringResource(R.string.generator_search_strategies)) },
        singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    val builtInTitle = stringResource(R.string.generator_built_in_strategies)
    val importedTitle = stringResource(R.string.generator_byedpimanager_strategies)
    val groups = remember(imported, builtInTitle, importedTitle) {
        listOf(builtInTitle to DpiStrategyCatalog.strategies, importedTitle to imported)
            .map { (title, group) -> title to group.map { it to it.arguments.joinToString(" ") } }
    }
    groups.forEach { (title, group) ->
            StrategyGroup(title, group.size, search, setAll = { enabled ->
                val ids = group.map { it.first.id }.toSet()
                settings = settings.copy(disabled =
                    if (enabled) settings.disabled - ids else settings.disabled + ids)
            }) {
                val visible = remember(group, search) { group.filter { (entry, args) -> matches(search, entry.name, args) } }
                visible.forEach { (entry, args) ->
                    key(entry.id) {
                        StrategyCard(entry.name, args, entry.id !in settings.disabled, {
                            settings = settings.copy(disabled =
                                if (it) settings.disabled - entry.id else settings.disabled + entry.id)
                        })
                    }
                }
            }
        }
    StrategyGroup(stringResource(R.string.generator_custom_strategies), settings.custom.size, search, initiallyExpanded = true, setAll = { enabled ->
        settings = settings.copy(custom = settings.custom.map { it.copy(enabled = enabled) })
    }) {
        val visible = remember(settings.custom, search) { settings.custom.filter { matches(search, it.name, it.args) } }
        visible.forEach { item ->
            key(item.id) {
            StrategyCard(item.name, item.args, item.enabled, { enabled ->
                settings = settings.copy(custom = settings.custom.map {
                    if (it.id == item.id) it.copy(enabled = enabled) else it
                })
            }) {
                TextButton(onClick = { onEdit(item) }) { Text(stringResource(R.string.generator_edit)) }
                TextButton(onClick = {
                    settings = settings.copy(custom = settings.custom.filterNot { it.id == item.id })
                }) { Text(stringResource(R.string.generator_delete)) }
            }
            }
        }
        OutlinedButton(onClick = {
            onEdit(DpiStrategyCatalog.Custom("custom-" + UUID.randomUUID(), "", ""))
        }) { Text(stringResource(R.string.generator_add_strategy)) }
    }
}

internal fun matches(search: String, name: String, arguments: String) =
    name.contains(search.trim(), ignoreCase = true) || arguments.contains(search.trim(), ignoreCase = true)

@Composable
internal fun StrategyGroup(
    title: String,
    count: Int,
    search: String,
    initiallyExpanded: Boolean = false,
    setAll: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    TextButton(onClick = { expanded = !expanded }) { Text("$title ($count)") }
    if (expanded || search.isNotBlank()) {
        if (count > 0) {
            Row {
                TextButton(onClick = { setAll(true) }) { Text(stringResource(R.string.generator_enable_all)) }
                TextButton(onClick = { setAll(false) }) { Text(stringResource(R.string.generator_disable_all)) }
            }
        }
        content()
    }
}

@Composable
internal fun StrategyToggle(name: String, enabled: Boolean, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        Switch(enabled, onCheckedChange = toggle)
    }
}

@Composable
internal fun StrategyCard(
    name: String,
    arguments: String,
    enabled: Boolean,
    toggle: (Boolean) -> Unit,
    content: (@Composable RowScope.() -> Unit)? = null
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            StrategyToggle(name, enabled, toggle)
            Text(arguments.ifBlank { stringResource(R.string.generator_no_arguments) }, style = MaterialTheme.typography.bodySmall)
            if (content != null) Row(content = content)
        }
    }
}

@Composable
internal fun CustomStrategyDialog(
    item: DpiStrategyCatalog.Custom,
    dismiss: () -> Unit,
    validate: (List<String>) -> String?,
    save: (DpiStrategyCatalog.Custom) -> Unit
) {
    var name by remember(item.id) { mutableStateOf(item.name) }
    var arguments by remember(item.id) { mutableStateOf(item.args) }
    var error by remember { mutableStateOf<String?>(null) }
    var validating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val validationUnavailable = stringResource(R.string.generator_byedpi_validation_unavailable)
    val invalidArguments = stringResource(R.string.generator_byedpi_invalid_arguments)
    AlertDialog(
        onDismissRequest = { if (!validating) dismiss() },
        properties = DialogProperties(dismissOnBackPress = !validating, dismissOnClickOutside = !validating),
        title = { Text(stringResource(R.string.generator_custom_strategy)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.generator_name)) },
                    modifier = Modifier.fillMaxWidth(), enabled = !validating, singleLine = true)
                OutlinedTextField(
                    arguments, { arguments = it; error = null },
                    label = { Text(stringResource(R.string.generator_byedpi_arguments)) }, enabled = !validating, isError = error != null,
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                    supportingText = { error?.let { Text(it) } }
                )
                if (validating) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.generator_validating_strategy), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !validating && name.isNotBlank() && arguments.isNotBlank(), onClick = {
                validating = true
                scope.launch {
                    try {
                        error = withContext(Dispatchers.Default) {
                            try {
                                val tokens = DpiStrategyArguments.customTokens(arguments)
                                validate(tokens)
                            } catch (e: IllegalArgumentException) {
                                e.message ?: invalidArguments
                            } catch (e: java.io.IOException) {
                                e.message ?: validationUnavailable
                            } catch (e: IllegalStateException) {
                                e.message ?: validationUnavailable
                            }
                        }
                        if (error == null) save(item.copy(name = name.trim(), args = arguments.trim()))
                    } finally {
                        validating = false
                    }
                }
            }) { Text(stringResource(R.string.generator_save)) }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !validating) { Text(stringResource(R.string.generator_cancel)) } }
    )
}
