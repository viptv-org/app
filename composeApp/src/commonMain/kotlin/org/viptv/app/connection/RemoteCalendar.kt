package org.viptv.app.connection

import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.app.features.calendar.*

@Serializable
internal data class CalendarRelease(val id: String, val card: Card, val date: String,
    val released: String? = null, val episode_title: String? = null, val season: Int? = null, val episode: Int? = null,
    val source: String? = null, val episode_card: Card? = null, val item_id: String? = null,
    val media_type: String? = null, val title: String? = null, val poster: String? = null,
    val video_id: String? = null, val watched: Boolean = false)
@Serializable
internal data class CalendarPage(val entries: List<CalendarRelease>, val next_cursor: String? = null, val complete: Boolean,
    val sources: List<String>? = null, val refresh_after_millis: Long? = null)
internal data class CalendarRead(val entries: List<CalendarEntry>, val sources: Set<CalendarSource>?, val refreshAfterMillis: Long?)
internal data class CalendarWindow(val start: String, val end: String, val days: List<CalendarDay>,
    val month: String? = null, val monthLabel: String? = null)
internal data class CalendarLabel(val day: String, val time: String, val aired: Boolean, val airMillis: Long?)
data class CalendarClock(val day: String, val millis: Long)
internal expect fun calendarWindow(offsetDays: Int = 0): CalendarWindow
internal expect fun calendarMonthWindow(offsetMonths: Int = 0): CalendarWindow
internal expect fun calendarLabel(date: String): CalendarLabel?
internal expect fun calendarClock(): CalendarClock

internal suspend fun RemoteConnection.calendar(window: CalendarWindow, type: String = "series",
    onPage: (List<CalendarEntry>) -> Unit = {}): CalendarRead = try {
    fetchCalendar(window, type, onPage)
} catch (error: RemoteFailure) {
    if (error.status != 400 || window.month == null) throw error
    fetchCalendar(window.copy(month = null), type, onPage)
}

private suspend fun RemoteConnection.fetchCalendar(window: CalendarWindow, type: String,
    onPage: (List<CalendarEntry>) -> Unit): CalendarRead {
    val codec = Json { ignoreUnknownKeys = true }
    val entries = mutableListOf<CalendarEntry>()
    val visibleDays = window.days.map { it.id }.toSet()
    val seen = mutableSetOf<String>()
    var sources: Set<CalendarSource>? = null
    var refreshAfter: Long? = null
    var offset = 0
    val monthParam = window.month?.encodeURLParameter()
    do {
        val query = if (monthParam != null) "month=$monthParam&type=${type.encodeURLParameter()}"
            else "type=${type.encodeURLParameter()}&start=${window.start}&end=${window.end}"
        val value = call("/api/calendar?$query&skip=$offset&limit=${if (offset == 0) 100 else 500}")
        val page = withContext(Dispatchers.Default) { codec.decodeFromJsonElement<CalendarPage>(value) }
        page.sources?.let { answered -> sources = sources.orEmpty() + answered.mapNotNull(CalendarSource::named) }
        page.refresh_after_millis?.takeIf { it >= 0 }?.let { delay -> refreshAfter = maxOf(refreshAfter ?: 0, delay) }
        entries += withContext(Dispatchers.Default) { page.entries.mapNotNull { release ->
            val rawDate = release.date.ifBlank { release.released.orEmpty() }
            val label = calendarLabel(rawDate) ?: return@mapNotNull null
            if (label.day !in visibleDays || !seen.add(release.id)) return@mapNotNull null
            val card = if (release.card.poster == null && release.poster != null) release.card.copy(poster = release.poster) else release.card
            val coordinates = release.episode?.let { e -> release.season?.let { "S$it E$e" } ?: "Episode $e" }
            CalendarEntry(release.id, label.day, label.time, card,
                subtitle = listOfNotNull(coordinates, release.episode_title).joinToString(" · ").takeIf { it.isNotBlank() },
                aired = label.aired, airMillis = label.airMillis, description = card.description,
                season = release.season?.toLong(), episode = release.episode?.toLong(), releaseDate = rawDate,
                source = CalendarSource.of(release.source), episodeCard = release.libraryEpisode(),
                watched = release.watched, mediaType = release.media_type)
        } }
        onPage(entries.toList())
        // While library lookups run later cursors are not stable: stop and let the caller re-read from the first page.
        if (page.complete || refreshAfter != null) break
        val next = page.next_cursor?.toIntOrNull()
            ?.takeIf { it > offset && it <= 10_000 }
            ?: throw RemoteFailure(502, "The server returned an invalid calendar page.")
        offset = next
    } while (true)
    return CalendarRead(entries, sources, refreshAfter)
}

internal suspend fun RemoteConnection.calendarAll(window: CalendarWindow,
    onPage: (List<CalendarEntry>) -> Unit = {}): CalendarRead = try {
    fetchCalendar(window, CALENDAR_TYPE_ALL, onPage)
} catch (error: RemoteFailure) {
    if (error.status != 400) throw error
    val rangeWindow = window.copy(month = null)
    if (window.month != null && (error.body ?: error.message)?.contains("month", ignoreCase = true) == true) {
        try {
            return fetchCalendar(rangeWindow, CALENDAR_TYPE_ALL, onPage)
        } catch (fallbackError: RemoteFailure) {
            if (fallbackError.status != 400) throw fallbackError
        }
    }
    mergeCalendars(rangeWindow, onPage)
}

private suspend fun RemoteConnection.mergeCalendars(window: CalendarWindow,
    onPage: (List<CalendarEntry>) -> Unit = {}): CalendarRead {
    val merged = mutableListOf<CalendarEntry>()
    var sources: Set<CalendarSource>? = null
    var refreshAfter: Long? = null
    var answered = false
    for (type in CalendarTypeRequests) {
        val read = try {
            calendar(window, type) { entries -> onPage((merged + entries).distinctReleases()) }
        } catch (error: RemoteFailure) {
            if (error.status != 422) throw error
            continue
        }
        answered = true
        merged += read.entries
        read.sources?.let { found -> sources = sources.orEmpty() + found }
        read.refreshAfterMillis?.let { delay -> refreshAfter = maxOf(refreshAfter ?: 0, delay) }
    }
    if (!answered) throw RemoteFailure(422, "The calendar is unavailable.")
    return CalendarRead(merged.distinctReleases(), sources, refreshAfter)
}

// A title can list under more than one Simkl calendar file, each with its own row id.
private fun List<CalendarEntry>.distinctReleases(): List<CalendarEntry> {
    val seen = mutableSetOf<String>()
    return filter { entry ->
        val identity = entry.card.identity
        seen.add("${identity.kind}|${identity.id}|${entry.releaseDate ?: entry.day}|${entry.season}|${entry.episode}")
    }.sortedBy { it.releaseDate ?: it.day }
}

private fun CalendarRelease.libraryEpisode(): Card? = episode_card?.takeIf { episode ->
    val parent = episode.parent_identity
    source == CalendarSource.Library.wire && episode.identity.episode != null && parent != null && sameSeries(parent, card.identity)
}

private fun sameSeries(first: MediaIdentity, second: MediaIdentity): Boolean {
    if (first.kind != second.kind || first.episode != null || second.episode != null) return false
    fun names(identity: MediaIdentity) = identity.ids.flatMap { listOf("${it.namespace}:${it.value}", it.value) }.toSet() + identity.id
    val firstIds = first.ids.map { "${it.namespace}:${it.value}" }.toSet()
    val secondIds = second.ids.map { "${it.namespace}:${it.value}" }.toSet()
    return first.id == second.id || (firstIds intersect secondIds).isNotEmpty() || first.id in names(second) || second.id in names(first)
}
