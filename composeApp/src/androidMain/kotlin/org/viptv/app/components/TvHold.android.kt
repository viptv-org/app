package org.viptv.app.components

import androidx.compose.ui.input.key.KeyEvent

internal actual fun KeyEvent.startsNewTvPress(): Boolean = nativeKeyEvent.repeatCount == 0
