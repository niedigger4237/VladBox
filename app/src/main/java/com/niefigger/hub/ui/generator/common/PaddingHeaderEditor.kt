package com.niefigger.hub.ui.generator.common

import com.niefigger.hub.R

import androidx.compose.ui.res.stringResource

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** Keep drafts in caller settings, including empty and temporarily invalid text. */
@Composable
internal fun PaddingHeaderEditor(values: Map<String, String>, enabled: Boolean,
                                 preserveSource: Boolean, change: (Map<String, String>) -> Unit) {
    GeneratorCard(stringResource(R.string.generator_padding_and_headers_s1_s4_h1_h4)) {
        Text(if (preserveSource) stringResource(R.string.generator_empty_fields_preserve_the_source_overrides_apply)
            else stringResource(R.string.generator_empty_fields_use_standard_wireguard_defaults_s),
            style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.generator_padding_and_header_values_must_match_the),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        for (n in 1..4) {
            val key = "s$n"
            GeneratorField("S$n", values[key].orEmpty(), enabled) { change(values + (key to it)) }
        }
        Text(stringResource(R.string.generator_headers_accept_a_number_or_a_non), style = MaterialTheme.typography.bodySmall)
        for (n in 1..4) {
            val key = "h$n"
            GeneratorField("H$n", values[key].orEmpty(), enabled) { change(values + (key to it)) }
        }
        TextButton(enabled = enabled, onClick = { change(emptyMap()) }) {
            Text(if (preserveSource) stringResource(R.string.generator_reset_to_source) else stringResource(R.string.generator_reset_to_defaults))
        }
    }
}
