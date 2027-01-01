package org.viptv.app.features.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.believedMillis

internal const val skippedNoticeMillis = 5_000L
internal const val creditsTailMillis = 10_000L

internal fun List<TvSkipRange>.within(durationMillis: Long?): List<TvSkipRange> {
    val length = durationMillis?.takeIf { it > 0 } ?: return this
    return mapNotNull { range ->
        range.copy(endMillis = if (range.openEnded) length else minOf(range.endMillis, length)).takeIf { it.startMillis < it.endMillis }
    }
}

internal fun TvSkipRange.skipsItself(intros: Boolean, credits: Boolean, durationMillis: Long?, nothingFollows: Boolean): Boolean = !mixed && when (kind) {
    TvSkipKind.Intro, TvSkipKind.Recap -> intros
    TvSkipKind.Credits -> credits && (scenesFollow(durationMillis) || nothingFollows && durationMillis != null)
}

internal fun List<TvSkipRange>.endCreditsStart(credits: Boolean, durationMillis: Long?): Long? =
    firstOrNull { it.kind == TvSkipKind.Credits && !(credits && !it.mixed && it.scenesFollow(durationMillis)) }?.startMillis

internal fun List<TvSkipRange>.endCreditsReached(position: Long, credits: Boolean, durationMillis: Long?): Boolean =
    endCreditsStart(credits, durationMillis)?.let { position >= it } == true

private fun TvSkipRange.scenesFollow(durationMillis: Long?) = !openEnded && durationMillis != null && durationMillis - endMillis > creditsTailMillis

internal class SegmentAutoSkip {
    var notice by mutableStateOf<TvSkipRange?>(null)
    private var opened: PlaybackInput? = null
    private var runFrom = 0L
    private var runChosen = false
    private val undone = mutableSetOf<Pair<TvSkipKind, Long>>()

    fun due(input: PlaybackInput?, position: Long, segments: List<TvSkipRange>, enabled: (TvSkipRange) -> Boolean): TvSkipRange? {
        if (input != null && input !== opened) {
            opened = input
            runFrom = input.positionMillis + input.timelineOffsetMillis
            runChosen = input.startChosen || input.positionMillis > 0
        }
        if (input?.place?.missed(PlayerFact.Progress(position, input.believedMillis)) == true) return null
        if (position < runFrom) { runFrom = position; runChosen = false }
        return segments.firstOrNull { range ->
            position in range.startMillis until range.endMillis && range.kind to range.startMillis !in undone && enabled(range) &&
                (runFrom < range.startMillis || runFrom == range.startMillis && !runChosen)
        }
    }

    fun skipped(range: TvSkipRange) { runFrom = range.endMillis; runChosen = false; notice = range }

    fun seeked(targetMillis: Long) { runFrom = targetMillis; runChosen = true }

    fun undo(range: TvSkipRange) { undone += range.kind to range.startMillis; notice = null }
}

internal val TvSkipRange.skippedLabel: String get() = when (kind) {
    TvSkipKind.Intro -> "Skipped intro"
    TvSkipKind.Recap -> "Skipped recap"
    TvSkipKind.Credits -> "Skipped credits"
}

internal const val undoSkipLabel = "Undo"
