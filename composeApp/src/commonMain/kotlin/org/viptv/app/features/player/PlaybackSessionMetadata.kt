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
    durationMillis: Long?,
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
    val programme = if (live) liveProgrammeTitle(programs, clock) else null
    val channelCard = channel?.channel?.card
    val sessionCard = mediaCard ?: title
    val card = if (live) channelCard ?: sessionCard else sessionCard
    val picture = if (live) channelCard ?: title else title ?: sessionCard
    return remember(card, picture, show, live, channel?.name, programme, input?.title, durationMillis) {
        mediaSessionMetadata(card, picture, show, if (live) channel?.name else null, input?.title, programme)
            ?.copy(durationMillis = durationMillis)
    }
}

private const val LiveProgrammeRefreshMillis = 15_000L