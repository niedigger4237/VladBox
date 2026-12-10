package com.niefigger.hub.ui.generator.common

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import java.util.Locale

/** Shared visual layout; callers retain their own preset and export semantics. */
@Composable
internal fun JunkPacketEditor(noJunk: Boolean, enabled: Boolean, onToggle: (Boolean) -> Unit,
                              onRandomize: () -> Unit, onReset: () -> Unit,
                              preset: @Composable () -> Unit = {},
                              fields: @Composable (String) -> Unit) {
    GeneratorCard(stringResource(R.string.generator_001)) {
        GeneratorToggle(stringResource(R.string.generator_002), noJunk, enabled, onToggle)
        if (noJunk) {
            Text(stringResource(R.string.generator_003),
                style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.generator_004),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } else {
            preset()
            listOf("Jc", "Jmin", "Jmax").forEach { fields(it) }
            GeneratorActions {
                TextButton(onClick = onRandomize, enabled = enabled) { Text(stringResource(R.string.generator_005)) }
                TextButton(onClick = onReset, enabled = enabled) { Text(stringResource(R.string.generator_006)) }
            }
        }
    }
}

@Composable
internal fun SignatureEditor(values: List<String>, xray: Boolean, enabled: Boolean,
                             fallbackHint: String, change: (List<String>) -> Unit,
                             extraActions: @Composable () -> Unit = {}) {
    GeneratorCard(if (xray) stringResource(R.string.generator_007) else stringResource(R.string.generator_008)) {
        values.take(if (xray) 1 else 5).forEachIndexed { index, value ->
            GeneratorField("I${index + 1}", value, enabled, false) { text ->
                change(values.toMutableList().apply { set(index, text) })
            }
        }
        Text(fallbackHint, style = MaterialTheme.typography.bodySmall)
        Text(if (xray) stringResource(R.string.generator_009) else stringResource(R.string.generator_010),
            style = MaterialTheme.typography.bodySmall)
        GeneratorActions {
            extraActions()
            TextButton(enabled = enabled, onClick = {
                change(if (xray) values.toMutableList().apply { set(0, "") } else List(5) { "" })
            }) { Text(stringResource(R.string.generator_011)) }
        }
    }
}

@Composable
internal fun WireSockMaskingEditor(domain: String, ip: String, browser: String, enabled: Boolean,
                                   ipOptions: List<String>, browserOptions: List<String>,
                                   onDomain: (String) -> Unit, onIp: (String) -> Unit,
                                   onBrowser: (String) -> Unit, extraActions: @Composable () -> Unit = {}) {
    GeneratorCard(stringResource(R.string.generator_012)) {
        GeneratorField(stringResource(R.string.generator_013), domain, enabled, change = onDomain)
        GeneratorChoice("Ip", ipOptions, ip, enabled, onIp, Icons.Filled.Description) {
            it.uppercase(Locale.ROOT)
        }
        GeneratorChoice("Ib", browserOptions, browser, enabled, onBrowser, Icons.Filled.Description) {
            when (it.lowercase(Locale.ROOT)) {
                "chrome" -> "Chrome"
                "firefox" -> "Firefox"
                "curl" -> "cURL"
                else -> it
            }
        }
        extraActions()
    }
}

@Composable
internal fun AwgAdvancedEditor(awg3: Boolean, ranges: Map<String, String>, enabled: Boolean,
                               onAwg3: (Boolean) -> Unit, onRanges: (Map<String, String>) -> Unit,
                               onRandomize: () -> Unit, note: String? = null,
                               awg31Options: @Composable () -> Unit) {
    GeneratorCard(stringResource(R.string.generator_014)) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        GeneratorToggle("AWG 3.0", awg3, enabled, onAwg3)
        if (awg3) {
            listOf("ContentPaddingAddition", "MaxHandshakeAttempts", "KeepaliveTimeout",
                "RejectAfterTime", "RekeyAfterTime", "RekeyTimeout").forEach { key ->
                GeneratorField(key, ranges[key].orEmpty(), enabled) { onRanges(ranges + (key to it)) }
            }
            TextButton(onClick = onRandomize, enabled = enabled) { Text(stringResource(R.string.generator_005)) }
        }
        awg31Options()
    }
}

@Composable
internal fun GeneratorNumberField(label: String, value: Int, enabled: Boolean, change: (Int) -> Unit) {
    // A numeric field always displays the actual exported model value.
    // Reject incomplete or overflowing edits instead of retaining a stale value.
    GeneratorField(label, value.toString(), enabled) { text ->
        if (text.isNotEmpty() && text.all { it in '0'..'9' })
            text.toIntOrNull()?.let(change)
    }
}

@Composable
internal fun NetworkEditor(mtu: Int?, keepalive: Int?, enabled: Boolean, preserveSource: Boolean,
                           onMtu: (Int?) -> Unit, onKeepalive: (Int?) -> Unit,
                           beforeMtu: @Composable () -> Unit = {},
                           beforeKeepalive: @Composable () -> Unit = {}) {
    GeneratorCard(stringResource(R.string.generator_015)) {
        beforeMtu()
        if (preserveSource) GeneratorToggle(stringResource(R.string.generator_016), mtu == null, enabled) {
            onMtu(if (it) null else 1420)
        }
        mtu?.let { GeneratorNumberField("MTU", it, enabled) { n -> onMtu(n) } }
        beforeKeepalive()
        if (preserveSource) GeneratorToggle(stringResource(R.string.generator_017), keepalive == null, enabled) {
            onKeepalive(if (it) null else 25)
        } else GeneratorToggle(stringResource(R.string.generator_018), keepalive != null, enabled) {
            onKeepalive(if (it) 25 else null)
        }
        keepalive?.let { GeneratorNumberField(stringResource(R.string.generator_019), it, enabled) { n -> onKeepalive(n) } }
    }
}
