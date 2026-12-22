package org.viptv.app.features.sources

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal expect fun browserSourceDrawerProperties(): DialogProperties

@Composable
internal fun BrowserSourceDrawer(back: () -> Unit, isPage: Boolean = true, drawer: @Composable () -> Unit) {
    org.viptv.app.components.InputDialog(onDismissRequest = back, properties = browserSourceDrawerProperties(), isPage = isPage) {
        var focused by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().onFocusChanged { focused = it.hasFocus }.focusGroup()) { drawer() }
        val focusManager = LocalFocusManager.current
        LaunchedEffect(Unit) {
            repeat(30) {
                withFrameNanos { }
                if (focused) return@LaunchedEffect
                focusManager.moveFocus(FocusDirection.Next)
            }
        }
    }
}
