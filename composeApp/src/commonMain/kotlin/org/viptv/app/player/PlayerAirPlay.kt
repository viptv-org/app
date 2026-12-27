package org.viptv.app.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

@Stable
internal class PlayerAirPlay {
    var available by mutableStateOf(false)
    var active by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
    var noticeSerial by mutableStateOf(0L)
        private set
    var choose: (() -> Unit)? = null
    var owner: Any? = null

    fun showNotice(text: String) {
        notice = text
        noticeSerial++
    }

    fun dismissNotice() {
        notice = null
    }
}

internal val LocalPlayerAirPlay = staticCompositionLocalOf<PlayerAirPlay?> { null }
