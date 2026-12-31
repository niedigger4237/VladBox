package com.niefigger.hub.ui.compose

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.niefigger.hub.ui.profile.CustomConfigEditorState
import org.json.JSONObject
import com.niefigger.hub.fmt.config.MasqueHandshake

@Composable
internal fun CustomConfigProfileScreen(
    state: CustomConfigEditorState,
    onEdit: (CustomConfigEditorState.() -> Boolean) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    menuItems: List<Pair<String, () -> Unit>>,
) {
    val (name, outbound, json) = state.draft
    val parsed = remember(json) { runCatching { JSONObject(json) } }
    val hd5 = parsed.getOrNull()?.let(MasqueHandshake::recognizes) == true
    val error = when {
        hd5 && (!outbound || !MasqueHandshake.validate(parsed.getOrThrow())) -> stringResource(R.string.profile_invalid_json)
        json.isBlank() -> stringResource(R.string.profile_enter_a_json_object)
        parsed.isFailure -> stringResource(R.string.profile_invalid_json)
        outbound && parsed.getOrNull()?.let { com.niefigger.hub.fmt.config.ProtonWarpProfile.recognizes(it) && !com.niefigger.hub.fmt.config.ProtonWarpProfile.validate(it) } == true -> stringResource(R.string.profile_invalid_json)
        outbound && !hd5 && parsed.getOrNull()?.let { com.niefigger.hub.fmt.config.ProtonWarpProfile.recognizes(it) } != true && parsed.getOrNull()?.optString("type").isNullOrBlank() -> stringResource(R.string.profile_outbound_requires_a_type)
        else -> null
    }
    val colors = MaterialTheme.colorScheme
    val highlight = remember(colors) {
        VisualTransformation { input ->
            val result = AnnotatedString.Builder(input.text)
            Regex(""""(?:\\.|[^"\\])*"|-?\d+(?:\.\d+)?|\b(?:true|false|null)\b""").findAll(input.text).forEach { token ->
                val color = if (token.value.startsWith("\"")) colors.primary else colors.tertiary
                result.addStyle(SpanStyle(color = color),token.range.first,token.range.last+1)
            }
            TransformedText(result.toAnnotatedString(),OffsetMapping.Identity)
        }
    }
    Column(Modifier.fillMaxSize()) {
        HubTopAppBar(title = stringResource(R.string.editor_custom_config),onNavigation = onClose,onBack = onClose,content = {
            TextButton(onClick = onSave,enabled = error == null) { Text(stringResource(R.string.editor_save)) }
            var expanded by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { expanded = true }) { Text("⋮") }
                DropdownMenu(expanded,{ expanded = false }) { menuItems.forEach { (label,action) -> DropdownMenuItem(text = { Text(label) },onClick = { expanded = false; action() }) } }
            }
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SimpleField(stringResource(R.string.editor_profile_name),name) { value -> onEdit { rename(value) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !outbound,onClick = { onEdit { setOutbound(false) } },label = { Text(stringResource(R.string.editor_full_config)) })
                FilterChip(selected = outbound,onClick = { onEdit { setOutbound(true) } },label = { Text(stringResource(R.string.editor_outbound_only)) })
            }
            Text(if (outbound) stringResource(R.string.profile_custom_outbound_hint) else stringResource(R.string.profile_custom_config_hint),style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { onEdit { undo() } },enabled = state.canUndo) { Text(stringResource(R.string.editor_undo)) }
                TextButton(onClick = { onEdit { redo() } },enabled = state.canRedo) { Text(stringResource(R.string.editor_redo)) }
                TextButton(onClick = { parsed.getOrNull()?.let { value -> onEdit { updateJson(value.toString(2)) } } },enabled = parsed.isSuccess) { Text(stringResource(R.string.editor_format)) }
            }
            if (outbound && error == null) parsed.getOrNull()?.let { node ->
                if (hd5 || com.niefigger.hub.fmt.config.MasqueImport.isMasque(node)) {
                    com.niefigger.hub.ui.generator.warp.Hd5ProfileEditor(node) { value ->
                        onEdit { updateJson(value.toString(2)) }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                BasicTextField(value = json,onValueChange = { value -> onEdit { updateJson(value) } },modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp).padding(12.dp),textStyle = TextStyle(color = colors.onSurface,fontFamily = FontFamily.Monospace,fontSize = 13.sp),cursorBrush = SolidColor(colors.primary),visualTransformation = highlight,keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            }
            Text(error ?: stringResource(R.string.profile_custom_json_valid),color = if (error != null) colors.error else colors.primary,style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.profile_config_size, json.lines().size, json.length),style = MaterialTheme.typography.bodySmall)
            Button(onClick = onSave,enabled = error == null,modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_save_profile)) }
        }
    }
}
