package org.viptv.app.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

internal val LocalKeyboardInsets = staticCompositionLocalOf<WindowInsets?> { null }

internal val LocalPageKeyboardInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
internal fun keyboardInsets(): WindowInsets = LocalKeyboardInsets.current
    ?: LocalPageKeyboardInsets.current?.union(WindowInsets.ime) ?: WindowInsets.ime

internal fun Modifier.aboveKeyboard(): Modifier = composed { windowInsetsPadding(keyboardInsets()) }

@Composable
internal expect fun platformKeyboardShown(): Boolean

@Composable
internal fun keyboardShown(): Boolean {
    val density = LocalDensity.current
    val simulated = LocalKeyboardInsets.current
    val shown = platformKeyboardShown()
    val insetsShown = keyboardInsets().getBottom(density) > 0
    return if (simulated != null) simulated.getBottom(density) > 0
    else shown || insetsShown
}

internal fun Modifier.backHidesKeyboardFirst(): Modifier = composed {
    val shown by rememberUpdatedState(keyboardShown())
    val keyboard = LocalSoftwareKeyboardController.current
    onPreviewKeyEvent { event ->
        if (!shown || event.key != Key.Back && event.key != Key.Escape) false
        else { if (event.type == KeyEventType.KeyDown) keyboard?.hide(); true }
    }
}

@Composable
internal fun AboveKeyboard(modifier: Modifier = Modifier, dismiss: (() -> Unit)? = null,
    content: @Composable BoxWithConstraintsScope.() -> Unit) {
    val back = if (dismiss == null) Modifier.backHidesKeyboardFirst() else Modifier.closesOnBack(close = dismiss)
    BoxWithConstraints(modifier.fillMaxSize().aboveKeyboard().then(back), content = content)
}
