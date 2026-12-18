package com.niefigger.hub.ui.generator.common

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun GeneratorHeader(title: String, subtitle: String, icon: ImageVector) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
            Icon(icon, null, Modifier.padding(14.dp).size(28.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable internal fun GeneratorCard(title: String, icon: ImageVector? = null, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurfaceVariant), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                icon?.let { Icon(it, null, tint = MaterialTheme.colorScheme.primary) }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}
@Composable internal fun GeneratorField(label: String, value: String, enabled: Boolean, singleLine: Boolean = true, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), enabled = enabled, singleLine = singleLine, maxLines = if (singleLine) 1 else 6, label = { Text(label) })
}

@Composable internal fun GeneratorToggle(label: String, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, change, enabled = enabled)
    }
}

@Composable internal fun GeneratorTile(title: String, subtitle: String, icon: ImageVector, enabled: Boolean, expanded: Boolean = false, onClick: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurfaceVariant), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            val disabledColor = contentColor.copy(alpha = 0.38f)
            CompositionLocalProvider(LocalContentColor provides if (enabled) contentColor else disabledColor) {
                Icon(icon, null, Modifier.size(26.dp),
                    tint = if (enabled) MaterialTheme.colorScheme.primary else disabledColor)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium)
                }
                GeneratorDisclosureArrow(expanded)
            }
        }
    }
}

/** Parent disclosure for a section, not a selector for an individual value. */
@Composable
internal fun GeneratorSectionTile(title: String, subtitle: String, icon: ImageVector,
                                  enabled: Boolean, expanded: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val foreground = colors.onPrimaryContainer
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.primaryContainer,
        contentColor = foreground,
        border = BorderStroke(1.dp, if (expanded && enabled) colors.primary else colors.outlineVariant)
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val content = if (enabled) foreground else foreground.copy(alpha = 0.38f)
            CompositionLocalProvider(LocalContentColor provides content) {
                Icon(icon, null, Modifier.size(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall)
                }
                GeneratorDisclosureArrow(expanded)
            }
        }
    }
}

@Composable
internal fun <T> GeneratorChoice(label: String, options: List<T>, value: T, enabled: Boolean,
                                 change: (T) -> Unit, icon: ImageVector? = null,
                                 display: @Composable (T) -> String = { it.toString() }) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box {
        if (icon != null) {
            GeneratorTile(label, display(value), icon, enabled, expanded) { expanded = true }
        } else {
            Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { expanded = true }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium)
                    Text(display(value), style = MaterialTheme.typography.bodyMedium)
                }
                GeneratorDisclosureArrow(expanded)
            }
        }
        DropdownMenu(expanded && enabled, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(display(option)) },
                    onClick = { expanded = false; change(option) },
                    trailingIcon = if (option == value) {
                        { Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.generator_selected)) }
                    } else null
                )
            }
        }
    }
}

/** Wrap action buttons when the viewport or system font scale is narrow. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GeneratorActions(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        content()
    }
}

/** Keep one icon and animate only its rotation, without swapping vectors. */
@Composable
private fun GeneratorDisclosureArrow(expanded: Boolean) {
    val angle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "disclosure"
    )
    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.rotate(angle))
}

/**
 * Animate layout size, not outgoing interactive content: on collapse the
 * controls leave composition immediately, so hidden actions cannot fire.
 */
@Composable
internal fun GeneratorExpandable(expanded: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().animateContentSize(tween(durationMillis = 180))
            .padding(start = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (expanded) content()
    }
}
