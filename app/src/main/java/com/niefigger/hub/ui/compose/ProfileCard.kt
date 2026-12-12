package com.niefigger.hub.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.niefigger.hub.R

@Composable
fun ProfileCard(
    name: String,
    protocol: String,
    address: String,
    status: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    traffic: String = "",
    actionsVisible: Boolean = true,
    editEnabled: Boolean = true,
    statusColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onStatus: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    canShare: Boolean = true,
    menuKey: Long = 0L,
    testing: Boolean = false,
    readOnlyDetails: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth().clickable(onClick = onSelect),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = if (selected) lerp(colors.surface, colors.primary, 0.20f) else lerp(colors.surface, colors.onSurface, 0.07f))
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (selected) Icon(painterResource(R.drawable.ic_profile_selected), null,
                    Modifier.size(24.dp), tint = colors.primary)
            }
            if (address.isNotEmpty() || traffic.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(address, Modifier.weight(1f), fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = colors.onSurface)
                    if (traffic.isNotEmpty()) Text(traffic, fontSize = 11.sp,
                        color = colors.onSurface)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(protocol, Modifier.background(colors.secondaryContainer, RoundedCornerShape(10.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp), fontSize = 12.sp, color = colors.onSecondaryContainer)
                if (testing) {
                    Spacer(Modifier.width(8.dp))
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = colors.primary)
                        Text(androidx.compose.ui.res.stringResource(R.string.connection_test_testing), fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else if (status.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Text(status, Modifier.weight(1f).then(if (onStatus != null) Modifier.clickable(onClick = onStatus) else Modifier),
                        fontSize = 12.sp, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!testing && status.isEmpty()) Spacer(Modifier.weight(1f))
                if (actionsVisible) {
                    IconButton(onClick = onEdit, enabled = editEnabled || readOnlyDetails, modifier = Modifier.size(44.dp)) {
                        Icon(painterResource(if (readOnlyDetails) R.drawable.ic_baseline_manage_search_24 else R.drawable.ic_image_edit),
                            androidx.compose.ui.res.stringResource(if (readOnlyDetails) R.string.auto_select_details else R.string.edit),
                            Modifier.size(22.dp), tint = if (editEnabled || readOnlyDetails) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.38f))
                    }
                    var expanded by remember(menuKey) { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { if (onRemove != null) expanded = true else onMore() }, modifier = Modifier.size(44.dp)) {
                            Icon(painterResource(R.drawable.ic_profile_overflow), androidx.compose.ui.res.stringResource(R.string.share), Modifier.size(22.dp), tint = colors.onSurface)
                        }
                        DropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expanded = false },
                            containerColor = lerp(colors.surface, colors.onSurface, 0.12f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            if (canShare && onShare != null) DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(R.string.share)) },
                                onClick = { expanded = false; onShare() })
                            DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(R.string.delete)) },
                                enabled = editEnabled && !selected,
                                onClick = { expanded = false; if (!selected) onRemove?.invoke() })
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun LightProfilePreview() {
    MaterialTheme(colorScheme = lightColorScheme()) {
        ProfileCard("OPLUS_CH_450", "AmneziaWG", "192.0.2.10:51820", "24 ms", true, {}, {}, {})
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun DarkProfilePreview() {
    MaterialTheme(colorScheme = darkColorScheme()) {
        ProfileCard("OPLUS_CH_450", "AmneziaWG", "192.0.2.10:51820", "24 ms", true, {}, {}, {})
    }
}
