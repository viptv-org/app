package org.viptv.app.player

import org.w3c.dom.HTMLVideoElement

// A media load resets playbackRate to defaultPlaybackRate, so the next source or recovery would lose a rate set alone.
internal fun HTMLVideoElement.playAtSpeed(speed: Double) {
    val rate = speed.coerceIn(0.25, 2.0)
    defaultPlaybackRate = rate
    playbackRate = rate
}
