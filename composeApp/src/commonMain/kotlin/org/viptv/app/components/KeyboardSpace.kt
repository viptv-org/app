package org.viptv.app.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed

internal val LocalKeyboardInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
internal fun keyboardInsets(): WindowInsets = LocalKeyboardInsets.current ?: WindowInsets.ime

internal fun Modifier.aboveKeyboard(): Modifier = composed { windowInsetsPadding(keyboardInsets()) }

@Composable
internal fun AboveKeyboard(modifier: Modifier = Modifier, content: @Composable BoxWithConstraintsScope.() -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize().aboveKeyboard(), content = content)
}
