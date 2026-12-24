package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest

@Stable
internal class ScreenCovers {
    private var up by mutableIntStateOf(0)
    val covered: Boolean get() = up > 0
    fun raise() { up++ }
    fun lower() { up-- }
}

internal val LocalScreenCovers = staticCompositionLocalOf<ScreenCovers?> { null }

@Composable
internal fun rememberScreenCovers(): ScreenCovers = remember { ScreenCovers() }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BehindCovers(covers: ScreenCovers, content: @Composable () -> Unit) {
    val keyboardStaysClosed = remember(covers) {
        PlatformTextInputInterceptor { request, next ->
            snapshotFlow { covers.covered }.collectLatest { covered -> if (!covered) next.startInputMethod(request) }
            awaitCancellation()
        }
    }
    InterceptPlatformTextInput(keyboardStaysClosed) {
        Box(Modifier.fillMaxSize().focusProperties { onEnter = { if (covers.covered) cancelFocusChange() } }.focusGroup()) { content() }
    }
}

@Composable
internal fun CoversScreen() {
    val covers = LocalScreenCovers.current ?: return
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    DisposableEffect(covers) {
        // Raised first: Android gives a cleared window its focus back at once, and that must not reach the page.
        covers.raise()
        focus.clearFocus(force = true)
        keyboard?.hide()
        onDispose(covers::lower)
    }
}
