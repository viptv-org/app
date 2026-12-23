package org.viptv.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.viptv.app.components.frameDelay
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.features.live.liveClock
import org.viptv.app.player.MediaSessionMetadata
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.liveProgrammeTitle
import org.viptv.app.player.mediaSessionMetadata
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveProgram

@Composable
internal fun rememberPlaybackSessionMetadata(
    input: PlaybackInput?,
    title: Card?,
    mediaCard: Card?,
    show: String?,
    live: Boolean,
    channel: LiveSurfChannel?,
    programs: List<LiveProgram>,
    liveNowMillis: Long?,
): MediaSessionMetadata? {
    var clock by remember(liveNowMillis) { mutableStateOf(liveNowMillis ?: liveClock().nowMillis) }
    LaunchedEffect(live, liveNowMillis) {
        if (liveNowMillis != null) {
            clock = liveNowMillis
            return@LaunchedEffect
        }
        while (live) {
            clock = liveClock().nowMillis
            frameDelay(LiveProgrammeRefreshMillis)
        }
    }
    return remember(title, mediaCard, show, live, channel, programs, clock, input?.title) {
        playbackSessionMetadata(input, title, mediaCard, show, live, channel, programs, clock)
    }
}

internal fun playbackSessionMetadata(input: PlaybackInput?, title: Card?, mediaCard: Card?, show: String?, live: Boolean,
    channel: LiveSurfChannel?, programs: List<LiveProgram>, nowMillis: Long): MediaSessionMetadata? {
    val channelCard = channel?.channel?.card
    val sessionCard = mediaCard ?: title
    val card = if (live) channelCard ?: sessionCard else sessionCard
    val picture = if (live) channelCard ?: title else title ?: sessionCard
    val programme = if (live) liveProgrammeTitle(programs, nowMillis) else null
    return mediaSessionMetadata(card, picture, show, if (live) channel?.name else null, input?.title, programme)
}

internal const val LiveProgrammeRefreshMillis = 15_000L
