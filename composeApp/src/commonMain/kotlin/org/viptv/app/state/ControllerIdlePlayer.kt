package org.viptv.app.state

import org.viptv.app.features.player.IdlePlayerClosedNotice

fun ApplicationController.viewerInput() {
    stillWatching.input()
    playerIdle.input()
}

fun ApplicationController.closeIdlePlayer() {
    val state = mutable.value
    if (state.screen != Screen.Player && state.playback == null) return
    closePlayer()
    navigate(Screen.Home, record = false)
    showNotice(IdlePlayerClosedNotice)
}

internal fun ApplicationController.closeIdlePlayerOnReturn(): Boolean {
    if (!playerIdle.expired()) return false
    if (mutable.value.playback == null && mutable.value.screen != Screen.Player) { playerIdle.closed(); return false }
    closeIdlePlayer()
    return true
}
