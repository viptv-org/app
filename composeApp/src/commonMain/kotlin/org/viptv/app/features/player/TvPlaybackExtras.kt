package org.viptv.app.features.player

import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.isLiveFavorite
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.state.playingFavoriteChannel
import org.viptv.engine.wire.Card

data class TvPlaybackExtras(
    val sourceLabel: String? = null,
    val sourceQuality: String? = null,
    val endTime: String? = null,
    val bufferLabel: String? = null,
    val skips: List<TvSkipRange> = emptyList(),
    val nextEpisode: Card? = null,
    val episodes: List<Card> = emptyList(),
    val thumbnails: List<TvScrubThumbnail> = emptyList(),
    val fallbackLabel: String? = null,
    val failureDescription: String? = null,
    val creditsLabel: String? = null,
    val skipIntros: Boolean = false,
    val skipCredits: Boolean = false,
    val liveFavourite: TvLiveFavourite? = null,
)

class TvLiveFavourite internal constructor(internal val input: PlaybackInput,
    internal val saved: Boolean, internal val pending: Boolean, internal val toggle: () -> Unit)

internal fun ApplicationState.tvLiveFavourite(input: PlaybackInput?, toggle: (PlaybackInput) -> Unit): TvLiveFavourite? {
    val playing = input ?: return null
    val channel = playingFavoriteChannel(playing) ?: return null
    return TvLiveFavourite(playing, isLiveFavorite(channel), mutations.isPending(liveFavoriteTarget(channel))) { toggle(playing) }
}

data class TvSkipRange(val startMillis: Long, val endMillis: Long, val kind: TvSkipKind = TvSkipKind.Intro, val mixed: Boolean = false,
    val openEnded: Boolean = false) {
    val label: String get() = when (kind) {
        TvSkipKind.Intro -> "Skip intro"
        TvSkipKind.Recap -> "Skip recap"
        TvSkipKind.Credits -> "Skip credits"
    }
}
enum class TvSkipKind { Intro, Recap, Credits }
data class TvScrubThumbnail(val startMillis: Long, val endMillis: Long, val image: String)
internal enum class TvPlayerScene { Controls, Buffer, Scrub, Tracks, Skip, Error }
