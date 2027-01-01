package org.viptv.app.components

import android.view.KeyEvent.ACTION_DOWN
import androidx.compose.ui.input.key.KeyEvent

internal actual fun KeyEvent.tvPressStart(): Long? = nativeKeyEvent.run {
    if (action == ACTION_DOWN && repeatCount == 0) downTime else null
}

internal actual fun KeyEvent.isCancelledOrRepeatedTvPress(): Boolean = nativeKeyEvent.run { isCanceled || action == ACTION_DOWN && repeatCount > 0 }
