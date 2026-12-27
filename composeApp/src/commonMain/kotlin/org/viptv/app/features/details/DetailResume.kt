package org.viptv.app.features.details

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.components.caption
import org.viptv.app.connection.DetailFocus
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.epochMillis
import org.viptv.app.connection.seasonNumber
import org.viptv.app.state.TitleContinuation
import org.viptv.app.state.continuesMovieCard
import org.viptv.app.state.isFinished
import org.viptv.app.state.isResuming
import org.viptv.app.state.resumeProgress
import org.viptv.app.state.resolveTitleContinuation
import org.viptv.app.state.sourceTarget
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot

val LocalDetailSeasonPicked = staticCompositionLocalOf<(title: Card, season: Long?) -> Unit> { { _, _ -> } }

internal data class DetailResume(val season: Long?, val episode: Long, val progress: Double?, val card: Card) {
    fun matches(card: Card): Boolean = card.identity.episode?.let { it.seasonNumber() == season.seasonNumber() && it.episode == episode } == true

    fun mark(card: Card): Card {
        val value = progress.resumeProgress() ?: return card
        return if (matches(card) && !card.isFinished() && !card.isResuming()) card.copy(progress = value) else card
    }
}

internal fun DetailResume?.shown(card: Card): Card = this?.mark(card) ?: card

internal fun DetailResume?.indexIn(episodes: List<Card>?): Int? =
    this?.let { target -> episodes?.indexOfFirst(target::matches)?.takeIf { it >= 0 } }

internal fun detailResume(detail: DetailSnapshot?, continuing: List<Card>, nowMillis: Long = epochMillis()): DetailResume? {
    val loaded = detail ?: return null
    val item = loaded.item
    if (item.identity.kind != "series" || item.identity.episode != null) return null
    val card = when (val continuation = resolveTitleContinuation(loaded, continuing, nowMillis)) {
        is TitleContinuation.Resume -> continuation.card
        is TitleContinuation.NextEpisode -> continuation.card
        TitleContinuation.Play, TitleContinuation.Finished -> return null
    }
    val coordinates = card.identity.episode ?: return null
    return DetailResume(coordinates.seasonNumber(), coordinates.episode, card.resumeProgress(), card)
}

internal fun DetailResume?.heroEpisode(detail: DetailSnapshot): Card? {
    val resume = this ?: return null
    detail.episodes.firstOrNull(resume::matches)?.let { return resume.mark(it) }
    return try { sourceTarget(resume.card, detail) } catch (_: LocalFailure) { null }
}

internal fun shownCard(detail: DetailSnapshot, continuing: List<Card>): Card =
    detailResume(detail, continuing).heroEpisode(detail) ?: detail.item

internal fun resuming(card: Card?): Boolean = card?.isResuming() == true

internal fun continuesMovie(card: Card, item: Card): Boolean = continuesMovieCard(card, item)

internal fun detailItem(detail: DetailSnapshot, continuing: List<Card>): Card {
    val item = detail.item
    if (item.identity.kind == "series" || item.identity.episode != null) return item
    return when (val continuation = resolveTitleContinuation(detail, continuing)) {
        is TitleContinuation.Resume -> continuation.card
        TitleContinuation.Finished -> if (item.progress != null) item.copy(progress = null) else item
        TitleContinuation.Play, is TitleContinuation.NextEpisode -> item
    }
}

internal fun heroPlayLabel(card: Card?): String =
    (if (resuming(card)) "Resume" else "Play") + card?.identity?.episode?.let { " ${it.caption()}" }.orEmpty()

private val spacedEpisode = Regex("(S\\d+) (E\\d+)")

internal fun keepEpisodeOnOneLine(label: String): String = label.replace(spacedEpisode, "$1\u00A0$2")

@Stable
internal class SeasonChoice(settled: Boolean = false, number: Long? = null, landed: Boolean = false) {
    private class Kept(val number: Long?)
    private var kept by mutableStateOf(if (settled) Kept(number) else null)
    private var landedState by mutableStateOf(landed)

    val settled: Boolean get() = kept != null
    val landed: Boolean get() = landedState

    fun selected(seasons: List<DetailSeason>, resume: DetailResume?): DetailSeason? =
        kept?.let { choice -> seasons.find { it.number == choice.number } }
            ?: resume?.let { target -> seasons.find { it.number == target.season } }
            ?: seasons.firstOrNull { (it.number ?: 0L) > 0L } ?: seasons.firstOrNull()

    fun pick(number: Long?) { kept = Kept(number); landedState = true }

    fun keep(season: DetailSeason?) {
        landedState = true
        if (kept == null && season != null) kept = Kept(season.number)
    }

    companion object {
        val Saver = listSaver<SeasonChoice, Any?>(save = { listOf(it.settled, it.kept?.number, it.landed) },
            restore = { SeasonChoice(it[0] as Boolean, it[1] as Long?, it[2] as Boolean) })
    }
}

@Composable
internal fun rememberSeasonChoice(detail: DetailSnapshot?, focus: DetailFocus? = null): SeasonChoice =
    rememberSaveable(detail?.item?.identity, saver = SeasonChoice.Saver) {
        SeasonChoice(settled = focus?.season != null, number = focus?.season)
    }

@Composable
internal fun LandOnResume(choice: SeasonChoice, list: LazyListState, index: Int?, season: DetailSeason?, clearance: Dp = 0.dp) {
    val clearancePx = with(LocalDensity.current) { clearance.toPx() }
    val shown by rememberUpdatedState(season)
    var landing by remember(choice) { mutableStateOf(false) }
    LaunchedEffect(choice, list, index) {
        if (index == null || choice.landed) return@LaunchedEffect
        landing = true
        try { list.requestScrollToItem(index, -clearancePx.toInt()) } finally { landing = false }
        choice.keep(shown)
    }
    LaunchedEffect(choice, list) {
        snapshotFlow { list.isScrollInProgress }.collect { scrolling -> if (scrolling && !landing) choice.keep(shown) }
    }
}
