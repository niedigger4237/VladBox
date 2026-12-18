package com.niefigger.hub.ui.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Give the editor's scroll container the actual visible viewport.
 * The top app bar owns status-bar insets; navigationBarsPadding consumes its
 * share of the IME inset so the navigation bar is never counted twice.
 */
@Composable
internal fun ProfileEditorTheme(content: @Composable () -> Unit) {
    HubTheme {
        Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
            content()
        }
    }
}
