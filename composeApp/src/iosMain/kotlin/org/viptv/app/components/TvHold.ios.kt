package org.viptv.app.components

import androidx.compose.ui.input.key.KeyEvent

internal actual fun KeyEvent.tvPressStart(): Long? = null

internal actual fun KeyEvent.isCancelledOrRepeatedTvPress(): Boolean = false
