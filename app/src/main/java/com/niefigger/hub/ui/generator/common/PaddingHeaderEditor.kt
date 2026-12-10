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
    GeneratorCard(stringResource(R.string.generator_022)) {
        Text(if (preserveSource) stringResource(R.string.generator_023)
            else stringResource(R.string.generator_024),
            style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.generator_025),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        for (n in 1..4) {
            val key = "s$n"
            GeneratorField("S$n", values[key].orEmpty(), enabled) { change(values + (key to it)) }
        }
        Text(stringResource(R.string.generator_026), style = MaterialTheme.typography.bodySmall)
        for (n in 1..4) {
            val key = "h$n"
            GeneratorField("H$n", values[key].orEmpty(), enabled) { change(values + (key to it)) }
        }
        TextButton(enabled = enabled, onClick = { change(emptyMap()) }) {
            Text(if (preserveSource) stringResource(R.string.generator_027) else stringResource(R.string.generator_006))
        }
    }
}
