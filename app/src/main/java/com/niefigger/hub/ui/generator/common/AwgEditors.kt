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
    GeneratorCard(stringResource(R.string.generator_junk_packets)) {
        GeneratorToggle(stringResource(R.string.generator_disable_awg_1_0), noJunk, enabled, onToggle)
        if (noJunk) {
            Text(stringResource(R.string.generator_jc_jmin_jmax_s1_s4_and_h1),
                style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.generator_removing_non_default_server_padding_or_headers),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } else {
            preset()
            listOf("Jc", "Jmin", "Jmax").forEach { fields(it) }
            GeneratorActions {
                TextButton(onClick = onRandomize, enabled = enabled) { Text(stringResource(R.string.generator_randomize)) }
                TextButton(onClick = onReset, enabled = enabled) { Text(stringResource(R.string.generator_reset_to_defaults)) }
            }
        }
    }
}

@Composable
internal fun SignatureEditor(values: List<String>, xray: Boolean, enabled: Boolean,
                             fallbackHint: String, change: (List<String>) -> Unit,
                             extraActions: @Composable () -> Unit = {}) {
    GeneratorCard(if (xray) stringResource(R.string.generator_protocol_masking_i1) else stringResource(R.string.generator_protocol_masking_i1_i5)) {
        values.take(if (xray) 1 else 5).forEachIndexed { index, value ->
            GeneratorField("I${index + 1}", value, enabled, false) { text ->
                change(values.toMutableList().apply { set(index, text) })
            }
        }
        Text(fallbackHint, style = MaterialTheme.typography.bodySmall)
        Text(if (xray) stringResource(R.string.generator_xray_requires_static_hexadecimal_i1_tags) else stringResource(R.string.generator_enter_signature_tags_for_example_b_0xaabb),
            style = MaterialTheme.typography.bodySmall)
        GeneratorActions {
            extraActions()
            TextButton(enabled = enabled, onClick = {
                change(if (xray) values.toMutableList().apply { set(0, "") } else List(5) { "" })
            }) { Text(stringResource(R.string.generator_reset_to_presets)) }
        }
    }
}

@Composable
internal fun WireSockMaskingEditor(domain: String, ip: String, browser: String, enabled: Boolean,
                                   ipOptions: List<String>, browserOptions: List<String>,
                                   onDomain: (String) -> Unit, onIp: (String) -> Unit,
                                   onBrowser: (String) -> Unit, extraActions: @Composable () -> Unit = {}) {
    GeneratorCard(stringResource(R.string.generator_protocol_masking)) {
        GeneratorField(stringResource(R.string.generator_id_domain), domain, enabled, change = onDomain)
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
    GeneratorCard(stringResource(R.string.generator_advanced_obfuscation)) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        GeneratorToggle("AWG 3.0", awg3, enabled, onAwg3)
        if (awg3) {
            listOf("ContentPaddingAddition", "MaxHandshakeAttempts", "KeepaliveTimeout",
                "RejectAfterTime", "RekeyAfterTime", "RekeyTimeout").forEach { key ->
                GeneratorField(key, ranges[key].orEmpty(), enabled) { onRanges(ranges + (key to it)) }
            }
            TextButton(onClick = onRandomize, enabled = enabled) { Text(stringResource(R.string.generator_randomize)) }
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
    GeneratorCard(stringResource(R.string.generator_network)) {
        beforeMtu()
        if (preserveSource) GeneratorToggle(stringResource(R.string.generator_preserve_original_mtu), mtu == null, enabled) {
            onMtu(if (it) null else 1420)
        }
        mtu?.let { GeneratorNumberField("MTU", it, enabled) { n -> onMtu(n) } }
        beforeKeepalive()
        if (preserveSource) GeneratorToggle(stringResource(R.string.generator_preserve_original_keepalive), keepalive == null, enabled) {
            onKeepalive(if (it) null else 25)
        } else GeneratorToggle(stringResource(R.string.generator_persistent_keepalive), keepalive != null, enabled) {
            onKeepalive(if (it) 25 else null)
        }
        keepalive?.let { GeneratorNumberField(stringResource(R.string.generator_keepalive_seconds_0_off), it, enabled) { n -> onKeepalive(n) } }
    }
}
