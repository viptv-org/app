package org.viptv.app.features.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.believedMillis

internal const val skippedNoticeMillis = 5_000L
internal const val creditsTailMillis = 10_000L
internal const val joinedGapMillis = 3_000L

internal data class SkipRun(val parts: List<TvSkipRange>) {
    val startMillis: Long get() = parts.first().startMillis
    val endMillis: Long get() = parts.maxOf { it.endMillis }
    val label: String get() = "Skip $names"
    val skippedLabel: String get() = "Skipped $names"
    private val names get() = parts.map { it.kind.name.lowercase() }.distinct().joinToString(" and ")

    operator fun contains(positionMillis: Long) = positionMillis in startMillis until endMillis
    fun left(positionMillis: Long) = SkipRun(parts.filter { it.endMillis > positionMillis }.ifEmpty { parts })
    fun startingAt(first: (TvSkipRange) -> Boolean): SkipRun? = parts.dropWhile { !first(it) }.takeIf { it.isNotEmpty() }?.let(::SkipRun)
    fun joins(range: TvSkipRange) = (parts + range).all { !it.mixed && it.kind != TvSkipKind.Credits } && range.startMillis <= endMillis + joinedGapMillis
}

internal fun List<TvSkipRange>.skipRuns(): List<SkipRun> {
    val runs = mutableListOf<SkipRun>()
    for (range in sortedBy { it.startMillis }) {
        val joined = runs.indexOfLast { it.joins(range) }
        if (joined < 0) runs += SkipRun(listOf(range)) else runs[joined] = SkipRun(runs[joined].parts + range)
    }
    return runs
}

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
    var notice by mutableStateOf<SkipRun?>(null)
    private var opened: PlaybackInput? = null
    private var runFrom = 0L
    private var runChosen = false
    private val undone = mutableSetOf<Pair<TvSkipKind, Long>>()

    fun due(input: PlaybackInput?, position: Long, segments: List<TvSkipRange>, enabled: (TvSkipRange) -> Boolean): SkipRun? {
        if (input != null && input !== opened) {
            opened = input
            runFrom = input.positionMillis + input.timelineOffsetMillis
            runChosen = input.startChosen || input.positionMillis > 0
        }
        if (input?.place?.missed(PlayerFact.Progress(position, input.believedMillis)) == true) return null
        if (position < runFrom) { runFrom = position; runChosen = false }
        return segments.filter { enabled(it) && it.kind to it.startMillis !in undone }.skipRuns().firstNotNullOfOrNull { run ->
            run.startingAt { range ->
                position in range.startMillis until range.endMillis && (runFrom < range.startMillis || runFrom == range.startMillis && !runChosen)
            }
        }
    }

    fun skipped(run: SkipRun) { runFrom = run.endMillis; runChosen = false; notice = run }

    fun seeked(targetMillis: Long) { runFrom = targetMillis; runChosen = true }

    fun undo(run: SkipRun) { undone += run.parts.map { it.kind to it.startMillis }; notice = null }
}

internal const val undoSkipLabel = "Undo"
