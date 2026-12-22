package org.viptv.app.state

import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal class PlaybackKey(val title: Card?, val source: String?) {
    override fun equals(other: Any?): Boolean = other is PlaybackKey && source == other.source &&
        (title === other.title || title != null && other.title != null && sameTitle(title, other.title))
    override fun hashCode(): Int = source.hashCode()
}

internal fun playbackKey(title: Card?, source: SourceCandidate?): PlaybackKey? =
    if (title == null && source == null) null else PlaybackKey(title, source?.id)

internal fun PlaybackInput.playsAnotherTitle(title: Card?): Boolean {
    val own = (owner as? PlaybackKey)?.title ?: return false
    return title == null || !sameTitle(own, title)
}

internal fun playerScreenKey(playback: Any?, failure: PlaybackFailure?): Any = playback to (failure == PlaybackFailure.NotReady)

data class PlaybackSegments(private val input: PlaybackInput? = null, private val ranges: List<TvSkipRange> = emptyList()) {
    internal fun of(playback: PlaybackInput?): List<TvSkipRange> = if (playback != null && playback === input) ranges else emptyList()
}

internal class CurrentPlayback(val key: PlaybackKey?, val input: PlaybackInput?, val segments: List<TvSkipRange>)

internal fun ApplicationState.currentPlayback(): CurrentPlayback {
    val key = playbackKey(sourceTitle, playingSource)
    val input = playback?.takeIf { it.owner == null || it.owner == key }
    return CurrentPlayback(key, input, playbackSegments.of(input))
}
