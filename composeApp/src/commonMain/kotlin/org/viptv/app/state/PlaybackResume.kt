package org.viptv.app.state

import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.components.isWatched
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.epochMillis
import org.viptv.app.connection.seasonNumber
import org.viptv.app.connection.airedEpisodes
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState

internal const val FINISHED_PROGRESS_PERCENT = 90L
internal const val FINISHED_PROGRESS_FRACTION = 0.90
internal const val REWATCH_PROGRESS_PERCENT = 5L
internal const val REWATCH_UNKNOWN_LENGTH_MILLIS = 180_000L
internal const val PROGRESS_OF_UNKNOWN_LENGTH = -1.0

internal sealed interface PlaybackProgressState {
    data object Unstarted : PlaybackProgressState
    data class Resume(val positionMillis: Long, val progress: Double?) : PlaybackProgressState
    data object Finished : PlaybackProgressState
}

internal enum class CardWatchState { Unwatched, InProgress, Watched }

internal sealed interface TitleContinuation {
    data object Play : TitleContinuation
    data class Resume(val card: Card, val progress: Double) : TitleContinuation
    data class NextEpisode(val card: Card) : TitleContinuation
    data object Finished : TitleContinuation
}

internal fun reachedFinishedThreshold(positionMillis: Long, durationMillis: Long): Boolean =
    reachedPercent(positionMillis, durationMillis, FINISHED_PROGRESS_PERCENT)

internal fun reachedRewatchThreshold(positionMillis: Long, durationMillis: Long?): Boolean =
    if (durationMillis == null || durationMillis <= 0L) positionMillis >= REWATCH_UNKNOWN_LENGTH_MILLIS
    else reachedPercent(positionMillis, durationMillis, REWATCH_PROGRESS_PERCENT)

private fun reachedPercent(positionMillis: Long, durationMillis: Long, percent: Long): Boolean {
    if (durationMillis <= 0L || positionMillis <= 0L) return false
    if (positionMillis >= durationMillis) return true
    return if (durationMillis <= Long.MAX_VALUE / 100L) positionMillis * 100L >= durationMillis * percent
    else positionMillis.toDouble() / durationMillis.toDouble() >= percent / 100.0
}

internal fun playbackProgressState(
    positionMillis: Long,
    durationMillis: Long?,
    ended: Boolean = false,
    watched: Boolean = false,
    creditsStartMillis: Long? = null,
): PlaybackProgressState {
    val validDuration = durationMillis?.takeIf { it > 0L }
    val validPosition = positionMillis.coerceAtLeast(0L)
    val inCredits = creditsStartMillis != null && validDuration != null && validPosition >= creditsStartMillis
    val finished = ended || watched || inCredits || (validDuration != null && reachedFinishedThreshold(validPosition, validDuration))
    if (finished) return PlaybackProgressState.Finished
    if (validPosition <= 0L) return PlaybackProgressState.Unstarted
    val fraction = validDuration?.let { (validPosition.toDouble() / it.toDouble()).resumableProgress() }
    return PlaybackProgressState.Resume(validPosition, fraction)
}

internal fun Double?.isFinishedProgress(): Boolean =
    this != null && isFinite() && this >= FINISHED_PROGRESS_FRACTION

internal fun Double?.resumableProgress(): Double? =
    this?.takeIf { it.isFinite() && it > 0.0 && it < FINISHED_PROGRESS_FRACTION }

internal fun Card.watchState(): CardWatchState = when {
    isWatched() || progress.isFinishedProgress() -> CardWatchState.Watched
    progress.resumeProgress() != null -> CardWatchState.InProgress
    else -> CardWatchState.Unwatched
}

internal fun Card.isFinished(): Boolean = watchState() == CardWatchState.Watched

internal fun Card.resumableFraction(): Double? =
    if (isWatched()) null else progress.resumableProgress()

internal fun Double?.resumeProgress(): Double? = resumableProgress() ?: takeIf { it == PROGRESS_OF_UNKNOWN_LENGTH }

internal fun Card.resumeProgress(): Double? = if (isWatched()) null else progress.resumeProgress()

internal fun Card.isResuming(): Boolean = resumeProgress() != null

internal fun Card.placeOfUnknownLength(): Card =
    if (isWatched() || progress != null) this else copy(progress = PROGRESS_OF_UNKNOWN_LENGTH)

internal fun ContinuationEntry.shownCard(): Card = if (status == ContinuationStatus.RESUME) card.placeOfUnknownLength() else card

internal fun HomeSnapshot.withPlacesOfUnknownLength(page: ContinuationPage): HomeSnapshot {
    val shown = page.entries.associate { cardLookupKey(it.card) to it.shownCard() }
    return copy(rows = rows.map { row -> if (row.id == CONTINUE_ROW) row.copy(cards = row.cards.map { shown[cardLookupKey(it)] ?: it }) else row })
}

internal fun HomeSnapshot.withContinueRow(page: ContinuationPage?): HomeSnapshot {
    if (page == null) return this
    val cards = page.entries.take(HOME_CONTINUE_ROW_CAP).map { it.shownCard() }
    if (rows.none { it.id == CONTINUE_ROW }) return if (cards.isEmpty()) this else copy(rows = listOf(HomeRow(id = CONTINUE_ROW, title = "Continue Watching",
        provider_id = "library", state = RowState.READY, browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), cards = cards)) + rows)
    return copy(rows = rows.map { row ->
        if (row.id != CONTINUE_ROW) row else row.copy(cards = cards, state = if (cards.isEmpty()) RowState.EMPTY else RowState.READY) })
}

private val REGULAR_EPISODE_ORDER = compareBy<Card>(
    { it.identity.episode?.seasonNumber() ?: Long.MAX_VALUE },
    { it.identity.episode?.episode ?: Long.MAX_VALUE },
)

internal fun releasedRegularEpisodes(episodes: List<Card>, nowMillis: Long = epochMillis()): List<Card> =
    airedEpisodes(episodes, nowMillis).asSequence()
        .filter { card ->
            val coordinates = card.identity.episode
            coordinates != null && coordinates.seasonNumber() > 0L && coordinates.episode > 0L
        }
        .sortedWith(REGULAR_EPISODE_ORDER)
        .toList()

internal fun sameEpisodeCoordinates(first: Card, second: Card): Boolean {
    val a = first.identity.episode ?: return false
    val b = second.identity.episode ?: return false
    return a.seasonNumber() == b.seasonNumber() && a.episode == b.episode
}

private fun isAfterEpisode(candidate: Card, anchor: Card): Boolean {
    val c = candidate.identity.episode ?: return false
    val a = anchor.identity.episode ?: return false
    val candidateSeason = c.seasonNumber()
    val anchorSeason = a.seasonNumber()
    return candidateSeason > anchorSeason || (candidateSeason == anchorSeason && c.episode > a.episode)
}

private val imdbIdPattern = Regex("^tt\\d{1,16}$")

internal fun MediaIdentity.imdbId(): String? =
    id.takeIf(imdbIdPattern::matches)
        ?: ids.firstOrNull { it.namespace == "imdb" && imdbIdPattern.matches(it.value) }?.value

internal fun continuesMovieCard(card: Card, item: Card): Boolean {
    if (card.identity.episode != null || item.identity.episode != null) return false
    if (card.identity.kind != item.identity.kind || card.identity.kind == "series") return false
    if (card.metadata_origin != null && item.metadata_origin != null && card.metadata_origin != item.metadata_origin) return false
    if (card.identity.id == item.identity.id) return true
    val cardImdb = card.identity.imdbId()
    val itemImdb = item.identity.imdbId()
    return cardImdb != null && cardImdb == itemImdb
}

internal fun continuesSeriesCard(card: Card, item: Card): Boolean {
    val coordinates = card.identity.episode ?: return false
    val parent = card.parent_identity ?: return false
    if (card.identity.kind != "series" || coordinates.episode <= 0L || parent.episode != null || parent.kind != item.identity.kind) return false
    if (parent.id == item.identity.id) return true
    if (card.metadata_origin != null && item.metadata_origin != null && card.metadata_origin != item.metadata_origin) return false
    val parentImdb = parent.imdbId()
    val itemImdb = item.identity.imdbId()
    return parentImdb != null && parentImdb == itemImdb
}

internal fun resolveContinuationAfterFinished(regular: List<Card>, anchor: Card): TitleContinuation {
    val tail = regular.filter { isAfterEpisode(it, anchor) }
    tail.lastOrNull { it.isResuming() }?.let { episode ->
        return TitleContinuation.Resume(episode, requireNotNull(episode.resumeProgress()))
    }
    val lastWatched = tail.indexOfLast { it.isFinished() }
    val next = tail.getOrNull(lastWatched + 1) ?: return TitleContinuation.Finished
    return TitleContinuation.NextEpisode(next)
}

internal fun resolveSeriesEpisodesContinuation(episodes: List<Card>, nowMillis: Long = epochMillis()): TitleContinuation {
    val regular = releasedRegularEpisodes(episodes, nowMillis)
    regular.lastOrNull { it.isResuming() }?.let { episode ->
        return TitleContinuation.Resume(episode, requireNotNull(episode.resumeProgress()))
    }
    val lastWatched = regular.indexOfLast { it.isFinished() }
    if (lastWatched < 0) return TitleContinuation.Play
    val next = regular.getOrNull(lastWatched + 1) ?: return TitleContinuation.Finished
    return TitleContinuation.NextEpisode(next)
}

internal fun resolveTitleContinuation(
    detail: DetailSnapshot,
    continuing: List<Card>,
    nowMillis: Long = epochMillis(),
): TitleContinuation {
    val item = detail.item
    if (item.identity.episode != null) {
        if (item.isFinished()) return TitleContinuation.Finished
        return item.resumeProgress()?.let { TitleContinuation.Resume(item, it) } ?: TitleContinuation.Play
    }
    if (item.identity.kind != "series") {
        val matched = continuing.firstOrNull { continuesMovieCard(it, item) }
        if (matched != null) {
            if (matched.isFinished()) return TitleContinuation.Finished
            matched.resumeProgress()?.let { progress ->
                val resolved = if (item.progress == progress && !item.isWatched()) item
                else item.copy(progress = progress, badges = item.badges.filterNot { it.equals(WATCHED_BADGE, ignoreCase = true) })
                return TitleContinuation.Resume(resolved, progress)
            }
        }
        if (item.isFinished()) return TitleContinuation.Finished
        val progress = item.resumeProgress() ?: return TitleContinuation.Play
        val resolved = if (item.progress == progress) item else item.copy(progress = progress)
        return TitleContinuation.Resume(resolved, progress)
    }
    val regular = releasedRegularEpisodes(detail.episodes, nowMillis)
    val matched = continuing.firstOrNull { continuesSeriesCard(it, item) }
    if (matched != null) {
        val loaded = detail.episodes.firstOrNull { sameEpisodeCoordinates(it, matched) }
        if (matched.isFinished() || loaded?.isFinished() == true) {
            return resolveContinuationAfterFinished(regular, matched)
        }
        matched.resumeProgress()?.let { return TitleContinuation.Resume(matched, it) }
        loaded?.resumeProgress()?.let { return TitleContinuation.Resume(loaded, it) }
        return TitleContinuation.NextEpisode(matched)
    }
    return resolveSeriesEpisodesContinuation(detail.episodes, nowMillis)
}
