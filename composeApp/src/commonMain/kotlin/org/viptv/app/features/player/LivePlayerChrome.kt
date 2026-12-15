package org.viptv.app.features.player

import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card

private val LiveChannelKinds = setOf("channel", "tv", "live")

internal fun isLiveChannelTitle(title: Card?): Boolean =
    title?.identity?.kind?.lowercase() in LiveChannelKinds

internal fun isLivePlayback(input: PlaybackInput?, title: Card?, durationMillis: Long?,
    renderingLive: Boolean = false, liveReconnecting: Boolean = false, liveChannel: Boolean = false,
    liveSurfPlaying: Boolean = false): Boolean =
    input?.live == true || renderingLive || liveReconnecting || liveChannel || liveSurfPlaying ||
        (isLiveChannelTitle(title) && durationMillis == null)

internal data class PlayerChromePolicy(val live: Boolean) {
    val showsSeek: Boolean get() = !live
    val showsTimeline: Boolean get() = !live
    val showsSpeed: Boolean get() = !live
    val showsNext: Boolean get() = !live
    val showsEpisodes: Boolean get() = !live
}

internal fun playerChromePolicy(input: PlaybackInput?, title: Card?, durationMillis: Long?,
    renderingLive: Boolean = false, liveReconnecting: Boolean = false, liveChannel: Boolean = false,
    liveSurfPlaying: Boolean = false): PlayerChromePolicy =
    PlayerChromePolicy(isLivePlayback(input, title, durationMillis, renderingLive, liveReconnecting, liveChannel, liveSurfPlaying))
