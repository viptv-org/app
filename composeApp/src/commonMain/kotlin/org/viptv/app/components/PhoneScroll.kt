package org.viptv.app.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PhoneScroll {
    var scrolled by mutableStateOf(false)
        private set
    var barHidden by mutableStateOf(false)
        private set

    private var downDistance = 0f
    private var upDistance = 0f
    private var hide = 0f
    private var reveal = 0f

    internal fun thresholdsPx(hide: Float, reveal: Float) { this.hide = hide; this.reveal = reveal }

    internal fun onScrolled(canScrollBackward: Boolean) {
        scrolled = canScrollBackward
        if (!canScrollBackward) reset()
    }

    internal fun reset() {
        downDistance = 0f
        upDistance = 0f
        barHidden = false
    }

    // Scroll the page actually consumed: negative = down the page, positive = up.
    internal fun onScrollDelta(consumed: Float) {
        if (consumed < 0f) {
            upDistance = 0f
            downDistance -= consumed
            if (downDistance >= hide) barHidden = true
        } else if (consumed > 0f) {
            downDistance = 0f
            upDistance += consumed
            if (upDistance >= reveal) barHidden = false
        }
    }
}

internal val LocalPhoneScroll = compositionLocalOf<PhoneScroll?> { null }
