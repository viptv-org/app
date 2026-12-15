package org.viptv.app.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.window.PopupProperties

// Android popups handle Back before Compose sees it; drawers take Back through AboveKeyboard(dismiss) instead.
internal val DrawerPopupProperties = PopupProperties(focusable = true, dismissOnBackPress = false)

internal val LocalKeyboardInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
internal fun keyboardInsets(): WindowInsets = LocalKeyboardInsets.current ?: WindowInsets.ime

internal fun Modifier.aboveKeyboard(): Modifier = composed { windowInsetsPadding(keyboardInsets()) }

@Composable
internal expect fun platformKeyboardShown(): Boolean

@Composable
internal fun keyboardShown(): Boolean {
    val density = LocalDensity.current
    val simulated = LocalKeyboardInsets.current
    return if (simulated != null) simulated.getBottom(density) > 0
    else platformKeyboardShown() || WindowInsets.ime.getBottom(density) > 0
}

internal fun Modifier.backHidesKeyboardFirst(): Modifier = composed {
    val shown by rememberUpdatedState(keyboardShown())
    val keyboard = LocalSoftwareKeyboardController.current
    onPreviewKeyEvent { event ->
        if (!shown || event.key != Key.Back && event.key != Key.Escape) false
        else { if (event.type == KeyEventType.KeyDown) keyboard?.hide(); true }
    }
}

internal class SimulatedSystemBack {
    internal val callbacks = mutableStateListOf<() -> Unit>()
    fun press() = callbacks.last().invoke()
}

internal val LocalSimulatedSystemBack = staticCompositionLocalOf<SimulatedSystemBack?> { null }

@Composable
internal expect fun PlatformSystemBack(onBack: () -> Unit)

@Composable
private fun SystemBack(onBack: () -> Unit) {
    val simulated = LocalSimulatedSystemBack.current ?: return PlatformSystemBack(onBack)
    val current by rememberUpdatedState(onBack)
    DisposableEffect(simulated) {
        val callback = { current() }
        simulated.callbacks += callback
        onDispose { simulated.callbacks -= callback }
    }
}

@Composable
internal fun AboveKeyboard(modifier: Modifier = Modifier, dismiss: (() -> Unit)? = null,
    content: @Composable BoxWithConstraintsScope.() -> Unit) {
    if (dismiss != null) {
        val shown = keyboardShown()
        val keyboard = LocalSoftwareKeyboardController.current
        SystemBack { if (shown) keyboard?.hide() else dismiss() }
    }
    BoxWithConstraints(modifier.fillMaxSize().aboveKeyboard().backHidesKeyboardFirst(), content = content)
}
