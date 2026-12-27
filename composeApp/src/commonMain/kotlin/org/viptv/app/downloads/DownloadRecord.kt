package org.viptv.app.downloads

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.viptv.app.connection.SavedPlace
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.sameLookupIdentity
import org.viptv.app.state.FinishReport
import org.viptv.app.state.PlaybackProgressState
import org.viptv.app.state.playbackProgressState
import org.viptv.app.state.reachedRewatchThreshold
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal const val DOWNLOAD_PROBE_VERSION = 1

@Serializable
internal data class DownloadRecord(
    val id: String,
    val profileId: String,
    val card: Card,
    val seriesTitle: String? = null,
    val state: DownloadState = DownloadState.Queued,
    val bytesDone: Long = 0,
    val bytesTotal: Long? = null,
    val source: SourceCandidate? = null,
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val failure: String? = null,
    val addedAtMillis: Long,
    val watchedAtMillis: Long? = null,
    val keep: Boolean = false,
    val lastPlayedAtMillis: Long? = null,
    val positionMillis: Long = 0,
    val positionAtMillis: Long = 0,
    val durationMillis: Long? = null,
    val smart: Boolean = false,
    val retryAtMillis: Long? = null,
    val smartRetries: Int = 0,
    val subtitles: List<DownloadSubtitle> = emptyList(),
    val tracks: List<DownloadTrack> = emptyList(),
    val pinned: Boolean = false,
    val release: SourceCandidate? = null,
    val revision: Int = 0,
    val previous: DownloadPrevious? = null,
    val subtitlesFetched: Boolean = false,
    val subtitlesUnanswered: Boolean = false,
    val probeVersion: Int = 0,
    val subtitlesListed: Boolean = false,
    val segments: List<DownloadSegment>? = null,
    val unchecked: Boolean = false,
    val replaces: String? = null,
    val replacements: Int = 0,
    val replacementBytes: Long = 0,
    val unfit: List<SourceCandidate> = emptyList(),
    val rejected: List<SourceCandidate> = emptyList(),
    val rejectedFor: String? = null,
    val verdict: DownloadVerdict? = null,
    val serverTotal: Long? = null,
    val endsAtMillis: Long? = null,
) {
    val fileName: String get() = downloadFileName(replaces ?: id, revision)

    val probed: Boolean get() = probeVersion >= DOWNLOAD_PROBE_VERSION

    val incomplete: Boolean get() = state == DownloadState.Completed && endsAtMillis != null

    val storedBytes: Long get() = bytesDone + (previous?.bytes ?: 0)

    val previousFileName: String? get() = previous?.let { downloadFileName(id, it.revision) }

    val fileNames: List<String> get() = listOfNotNull(fileName, previousFileName) +
        (subtitles + previous?.subtitles.orEmpty()).map { it.fileName }

    fun replacement(): DownloadRecord? =
        if (picked() || replacements >= MAX_REPLACEMENTS || replacementBytes >= MAX_REPLACEMENT_BYTES) null
        else (revision + replacements + 1).let { next ->
            DownloadRecord("$id#$next", profileId, card, seriesTitle, addedAtMillis = addedAtMillis, revision = next, unchecked = true,
                replaces = id, replacementBytes = replacementBytes, unfit = unfit, rejected = rejected)
        }

    fun replacedBy(file: DownloadRecord): DownloadRecord = copy(revision = file.revision, source = file.source, mimeType = file.mimeType,
        bytesDone = file.bytesDone, bytesTotal = file.bytesTotal, serverTotal = file.serverTotal, subtitles = file.subtitles, tracks = file.tracks,
        probeVersion = file.probeVersion, subtitlesListed = file.subtitlesListed, subtitlesFetched = file.subtitlesFetched,
        subtitlesUnanswered = file.subtitlesUnanswered, failure = null, endsAtMillis = null)

    fun item(settings: DownloadSettings, replacing: Boolean = false): DownloadItem = DownloadItem(
        id = id, profileId = profileId, card = card, seriesTitle = seriesTitle, state = state,
        bytesDone = bytesDone, bytesTotal = bytesTotal, sourceLabel = source?.label,
        qualityHeight = source?.quality_height?.toInt(), failure = failure, addedAtMillis = addedAtMillis,
        watchedAtMillis = watchedAtMillis, expiresAtMillis = expiresAt(settings), keep = keep,
        lastPlayedAtMillis = lastPlayedAtMillis,
        sourceProvider = source?.let { it.presentation?.provider_name?.takeIf(String::isNotBlank) ?: it.provider_id },
        sourceDetail = source?.detail, format = downloadFormat(source, mimeType),
        tracks = tracks + subtitles.map { DownloadTrack("subtitle", it.language, it.label, embedded = false) },
        tracksKnown = probed && (subtitlesFetched || subtitlesUnanswered || !settings.downloadSubtitles), subtitlesListed = subtitlesListed,
        namedSubtitles = source?.subtitle_languages.orEmpty(), replacing = replacing, endsAtMillis = endsAtMillis,
    )

    fun expiresAt(settings: DownloadSettings): Long? {
        val watched = watchedAtMillis ?: return null
        val delay = settings.deleteWatchedAfterMillis ?: return null
        return if (keep) null else watched + delay
    }
}

internal fun DownloadRecord.outlasts(place: SavedPlace): Boolean = place.positionMillis == 0L && positionMillis > 0L &&
    watchedAtMillis == null && place.savedAtMillis != null && positionAtMillis > place.savedAtMillis

@Serializable
internal data class DownloadVerdict(val policy: String, val allowed: Boolean)

@Serializable
internal data class DownloadSubtitle(val id: String, val providerId: String, val language: String, val label: String, val fileName: String) {
    fun candidate() = org.viptv.engine.wire.SubtitleCandidate(id, providerId, language, label)
}

@Serializable
internal data class DownloadSegment(val kind: String, val startMillis: Long, val endMillis: Long, val mixed: Boolean = false, val openEnded: Boolean = false)

@Serializable
internal data class DownloadPrevious(val revision: Int, val source: SourceCandidate?, val mimeType: String?, val bytes: Long,
    val subtitles: List<DownloadSubtitle>, val tracks: List<DownloadTrack>, val subtitlesFetched: Boolean,
    val probeVersion: Int = 0, val subtitlesListed: Boolean = false, val subtitlesUnanswered: Boolean = false,
    val endsAtMillis: Long? = null, val again: Boolean = false)

@Serializable
internal data class OfflineProgress(val profileId: String, val card: Card, val positionMillis: Long, val durationMillis: Long?,
    val ended: Boolean, val atMillis: Long, @Transient val report: FinishReport? = null, val queuedAtMillis: Long = 0) {
    val finishes: Boolean get() = playbackProgressState(positionMillis, durationMillis, ended = ended) is PlaybackProgressState.Finished
    val rewatches: Boolean get() = !finishes && reachedRewatchThreshold(positionMillis, durationMillis)
}

internal fun queuedProgress(entries: List<OfflineProgress>): List<OfflineProgress> =
    entries.sortedBy { it.atMillis }.fold(emptyList()) { kept, next ->
        when {
            next.finishes -> listOf(next)
            next.rewatches -> kept.filter { it.finishes } + next
            kept.lastOrNull()?.finishes == true -> kept
            else -> kept.filter { it.finishes || it.rewatches } + next
        }
    }

@Serializable
internal data class PendingNext(
    val profileId: String,
    val series: Card,
    val seriesTitle: String?,
    val anchor: Card,
    val airAtMillis: Long,
    val storedAtMillis: Long = 0,
)

internal fun PendingNext.matches(profileId: String, series: Card): Boolean =
    this.profileId == profileId && sameLookupIdentity(this.series.parent_identity ?: this.series.identity, series.parent_identity ?: series.identity)

@Serializable
internal data class DownloadBook(
    val records: List<DownloadRecord> = emptyList(),
    val settings: DownloadSettingsRecord = DownloadSettingsRecord(),
    val progress: List<OfflineProgress> = emptyList(),
    val evicted: Int = 0,
    val pendingNext: List<PendingNext> = emptyList(),
    val limited: Map<String, String> = emptyMap(),
    val server: ServerIdentity? = null,
    val owners: Map<String, DownloadOwner> = emptyMap(),
    val evictions: Map<String, Int> = emptyMap(),
    val parked: List<DownloadShelf> = emptyList(),
    val discarded: List<String> = emptyList(),
) {
    val everyRecord: List<DownloadRecord> get() = records + parked.flatMap { it.records }

    fun allows(record: DownloadRecord): Boolean {
        val owner = record.replaces?.let { id -> records.firstOrNull { it.id == id } } ?: record
        return owner.verdict?.allowed ?: (owner.profileId !in limited)
    }

    fun adult(profileId: String): Boolean = owners[profileId]?.kids == false && profileId !in limited

    fun changingEvery(transform: (DownloadRecord) -> DownloadRecord): DownloadBook =
        copy(records = records.map(transform), parked = parked.map { shelf -> shelf.copy(records = shelf.records.map(transform)) })
}

@Serializable
internal data class DownloadSettingsRecord(
    val wifiOnly: Boolean = true,
    val maxQualityHeight: Int? = 1080,
    val storageLimitBytes: Long? = 50L shl 30,
    val deleteWatchedAfterMillis: Long? = 86_400_000L,
    val keepNextEpisodes: Int = 0,
    val downloadSubtitles: Boolean = true,
) {
    fun settings() = DownloadSettings(wifiOnly, maxQualityHeight, storageLimitBytes, deleteWatchedAfterMillis, keepNextEpisodes, downloadSubtitles)
}

internal fun DownloadSettings.record() =
    DownloadSettingsRecord(wifiOnly, maxQualityHeight, storageLimitBytes, deleteWatchedAfterMillis, keepNextEpisodes, downloadSubtitles)

internal fun downloadId(profileId: String, card: Card): String = "$profileId|${cardLookupKey(card)}"

internal fun DownloadBook.unusedId(base: String): String {
    val taken = everyRecord.mapTo(mutableSetOf()) { it.id }
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base@$it" }.first { it !in taken }
}

internal fun downloadFileName(id: String, revision: Int): String = downloadFileName(if (revision == 0) id else "$id#$revision")

internal fun downloadFileName(id: String): String {
    val safe = id.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").takeLast(80)
    val hash = id.fold(1125899906842597L) { acc, char -> 31 * acc + char.code }.toULong().toString(16)
    return "$safe-$hash.media"
}

internal val DownloadState.active: Boolean
    get() = this != DownloadState.Completed && this != DownloadState.Failed

internal fun downloadFormat(source: SourceCandidate?, mimeType: String?): String? =
    source?.presentation?.container?.takeIf(String::isNotBlank)
        ?: mimeType?.substringAfter('/')?.substringAfterLast('-')?.takeIf(String::isNotBlank)
        ?: source?.presentation?.delivery_format?.takeIf(String::isNotBlank)
