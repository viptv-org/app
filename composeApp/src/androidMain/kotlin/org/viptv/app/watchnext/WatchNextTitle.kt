package org.viptv.app.watchnext

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import androidx.tvprovider.media.tv.TvContractCompat.PreviewProgramColumns
import androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms
import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms
import androidx.tvprovider.media.tv.WatchNextProgram
import kotlinx.serialization.json.Json
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.seasonNumber
import org.viptv.app.images.signedOutArtwork
import org.viptv.app.state.isFinished
import org.viptv.app.state.isResuming
import org.viptv.app.state.resumableFraction
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationStatus

internal data class WatchNextTitle(val card: Card, val watchedAtMillis: Long, val progress: Progress?) {
    data class Progress(val positionMillis: Long, val durationMillis: Long)

    val key: String = (card.parent_identity ?: card.identity).let { Json.encodeToString(listOf(it.kind, it.id)) }
}

internal fun watchNextTitles(entries: List<ContinuationEntry>): List<WatchNextTitle> = entries.mapNotNull { entry ->
    when {
        entry.card.isFinished() -> null
        entry.status == ContinuationStatus.RESUME -> WatchNextTitle(entry.card, entry.record.updated_at_millis,
            WatchNextTitle.Progress(entry.record.position_millis, entry.record.duration_millis))
        entry.status == ContinuationStatus.NEXT -> WatchNextTitle(entry.card, entry.record.updated_at_millis, null)
        else -> null
    }
}.distinctBy { it.key }

internal fun localWatchNextTitles(cards: List<Card>, history: List<HistoryDisplay>): List<WatchNextTitle> {
    val watched = history.associate { cardLookupKey(it.entry.card) to it.entry.updated_at_millis }
    return cards.mapNotNull { card ->
        if (!card.isResuming()) return@mapNotNull null
        val fraction = card.resumableFraction()
        val duration = if (fraction == null) 0L else (card.metadata?.runtime_minutes ?: 0L) * 60_000
        WatchNextTitle(card, watched[cardLookupKey(card)] ?: return@mapNotNull null,
            WatchNextTitle.Progress((duration * (fraction ?: 0.0)).toLong(), duration))
    }.distinctBy { it.key }
}

// The launcher sorts by engagement time, so a title the app lists higher must not carry an older one.
internal fun engagementTimes(titles: List<WatchNextTitle>): List<Long> {
    var below = 0L
    return titles.asReversed().map { title -> maxOf(title.watchedAtMillis, below + 1).also { below = it } }.asReversed()
}

private const val LANDSCAPE_WIDTH = 640
private const val LANDSCAPE_HEIGHT = 360
private const val POSTER_WIDTH = 320
private const val POSTER_HEIGHT = 480

private val publishedColumns = listOf(
    WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
    PreviewProgramColumns.COLUMN_TYPE, PreviewProgramColumns.COLUMN_INTERNAL_PROVIDER_ID, PreviewProgramColumns.COLUMN_CONTENT_ID,
    PreviewProgramColumns.COLUMN_INTENT_URI, PreviewProgramColumns.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
    PreviewProgramColumns.COLUMN_DURATION_MILLIS, PreviewProgramColumns.COLUMN_POSTER_ART_ASPECT_RATIO,
    PreviewPrograms.COLUMN_TITLE, PreviewPrograms.COLUMN_SHORT_DESCRIPTION, PreviewPrograms.COLUMN_POSTER_ART_URI,
    PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER, PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER)

internal val rowProjection = (publishedColumns + listOf(WatchNextPrograms._ID, PreviewProgramColumns.COLUMN_BROWSABLE)).toTypedArray()

internal fun ContentValues.published(): Map<String, String?> = publishedColumns.associateWith(::getAsString)

internal fun WatchNextTitle.contentValues(id: String, engagedAtMillis: Long, open: Intent): ContentValues {
    val episode = card.identity.episode
    val landscape = signedOutArtwork(card.landscape, LANDSCAPE_WIDTH, LANDSCAPE_HEIGHT)
    val art = landscape ?: signedOutArtwork(card.poster, POSTER_WIDTH, POSTER_HEIGHT)
    val program = WatchNextProgram.Builder()
        .setWatchNextType(if (progress != null) WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else WatchNextPrograms.WATCH_NEXT_TYPE_NEXT)
        .setLastEngagementTimeUtcMillis(engagedAtMillis)
        .setType(when {
            episode != null -> PreviewProgramColumns.TYPE_TV_EPISODE
            card.identity.kind == "movie" -> PreviewProgramColumns.TYPE_MOVIE
            else -> PreviewProgramColumns.TYPE_TV_SERIES
        })
        .setInternalProviderId(id)
        .setContentId(id)
        .setIntentUri(Uri.parse(open.toUri(Intent.URI_INTENT_SCHEME)))
        .setTitle(card.title)
    card.description?.takeIf { it.isNotBlank() }?.let(program::setDescription)
    if (episode != null) {
        program.setEpisodeNumber(episode.episode.toInt())
        if (episode.season != null) program.setSeasonNumber(episode.seasonNumber().toInt())
    }
    if (progress != null && progress.durationMillis > 0) {
        program.setLastPlaybackPositionMillis(progress.positionMillis.toProviderMillis())
        program.setDurationMillis(progress.durationMillis.toProviderMillis())
    }
    if (art != null) {
        program.setPosterArtUri(Uri.parse(art))
        program.setPosterArtAspectRatio(if (landscape != null) PreviewProgramColumns.ASPECT_RATIO_16_9 else PreviewProgramColumns.ASPECT_RATIO_2_3)
    }
    val values = program.build().toContentValues()
    return ContentValues().apply {
        publishedColumns.forEach { column -> values.getAsString(column)?.let { put(column, it) } ?: putNull(column) }
    }
}

private fun Long.toProviderMillis(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
