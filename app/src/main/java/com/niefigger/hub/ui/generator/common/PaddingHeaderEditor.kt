package com.niefigger.hub.ui.generator.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** Keep drafts in caller settings, including empty and temporarily invalid text. */
@Composable
internal fun PaddingHeaderEditor(values: Map<String, String>, enabled: Boolean,
                                 preserveSource: Boolean, change: (Map<String, String>) -> Unit) {
    GeneratorCard("Padding and headers (S1–S4, H1–H4)") {
        Text(if (preserveSource) "Empty fields preserve the source. Overrides apply to all selected configurations."
            else "Empty fields use standard WireGuard defaults (S = 0, H = 1–4).",
            style = MaterialTheme.typography.bodySmall)
        Text("Padding and header values must match the server. Incorrect values can prevent the handshake.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        for (n in 1..4) {
            val key = "s$n"
            GeneratorField("S$n", values[key].orEmpty(), enabled) { change(values + (key to it)) }
        }
        Text("Headers accept a number or a non-overlapping min-max range.", style = MaterialTheme.typography.bodySmall)
        for (n in 1..4) {
            val key = "h$n"
            GeneratorField("H$n", values[key].orEmpty(), enabled) { change(values + (key to it)) }
        }
        TextButton(enabled = enabled, onClick = { change(emptyMap()) }) {
            Text(if (preserveSource) "Reset to source" else "Reset to defaults")
        }
    }
}
