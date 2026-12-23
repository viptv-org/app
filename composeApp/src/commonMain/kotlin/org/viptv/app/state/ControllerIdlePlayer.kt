package org.viptv.app.state

import org.viptv.app.features.player.IdlePlayerClosedNotice
import org.viptv.app.features.player.IdlePlayerInactiveNotice

fun ApplicationController.viewerInput() {
    stillWatching.input()
    playerIdle.input()
}

fun ApplicationController.closeIdlePlayer() {
    val state = mutable.value
    if (state.screen != Screen.Player && state.playback == null) return
    val ended = state.playbackEnded
    val paused = state.paused && state.presentation != null && state.playbackFailure == null && !playerIdle.buffering && !ended
    closePlayer()
    navigate(Screen.Home, record = false)
    if (!ended) showNotice(if (paused) IdlePlayerClosedNotice else IdlePlayerInactiveNotice)
}

internal fun ApplicationController.closeIdlePlayerOnReturn(): Boolean {
    if (!playerIdle.expired()) return false
    if (mutable.value.playback == null && mutable.value.screen != Screen.Player) { playerIdle.closed(); return false }
    closeIdlePlayer()
    return true
}
