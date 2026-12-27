package org.viptv.app.state

import androidx.compose.runtime.Immutable
import org.viptv.app.connection.failsHardFilter
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.languageCode
import org.viptv.app.player.languageName
import org.viptv.engine.wire.SourceCandidate

internal const val BEST_MATCH_ATTEMPT_LIMIT = 3

// One automatic Best match start and the fallbacks it may walk. It ends with the third failed start, a presented
// frame, or the viewer's Stop, pick or Back.
@Immutable
data class BestMatchSession(
    val ranked: List<SourceCandidate>,
    val attempts: Int = 1,
    val tried: List<String> = emptyList(),
    val failed: List<String> = emptyList(),
    val demoted: List<String> = emptyList(),
    val playingId: String? = null,
    val exhausted: Boolean = false,
    val reuseContext: org.viptv.app.connection.RankingContext? = null,
    val expanded: Boolean = false,
    val reuseAudioLanguages: Map<String, String> = emptyMap(),
    val startOver: Boolean = false,
    val fromDownload: Boolean = false,
)

// The 2 s notice between a failed start and the next attempt.
@Immutable
data class BestMatchFallback(val reason: String, val next: SourceCandidate?, val step: String = FALLBACK_STEP_NEXT) {
    val message: String get() = "$reason. $step"
}

internal fun BestMatchSession.failed(id: String, dolbyVision: Boolean): BestMatchSession = copy(
    failed = failed + id,
    tried = (tried + id).distinct(),
    demoted = if (dolbyVision) (demoted + ranked.filter { it.riskyDolbyVision() }.map { it.id }).distinct() else demoted,
)

internal fun BestMatchSession.nextTarget(): SourceCandidate? =
    ranked.firstOrNull { it.id !in tried && it.id !in demoted && !it.failsHardFilter() }

// Dolby Vision without a base layer this device can decode is the decode class the ranking cannot see yet (core#32).
internal fun SourceCandidate.riskyDolbyVision(): Boolean = "dv" in dynamic_range

internal fun failedSourcesNotice(count: Int): String =
    "$count ${if (count == 1) "source" else "sources"} couldn’t start on this device. Choose a source."

internal const val FALLBACK_REASON_FAILED = "This source could not play"
internal const val FALLBACK_REASON_UNDECODABLE = "This device can’t decode this stream"
internal const val FALLBACK_REASON_TIMEOUT = "This source did not start"
internal const val FALLBACK_REASON_DEVICE_STALLED = "This device couldn’t show the video"
internal const val FALLBACK_REASON_DOWNLOAD = "This download could not play"
internal const val FALLBACK_REASON_NOT_READY = "This source isn’t ready yet"
internal const val FALLBACK_REASON_INCOMPLETE = "This download is incomplete"
internal const val FALLBACK_STEP_NEXT = "Trying the next best source…"
internal const val FALLBACK_STEP_STREAM = "Continuing from a stream…"

internal val PlaybackFailure.reason: String get() = when (this) {
    PlaybackFailure.Failed, PlaybackFailure.NotReopened, PlaybackFailure.RecordingEnded -> FALLBACK_REASON_FAILED
    PlaybackFailure.Undecodable -> FALLBACK_REASON_UNDECODABLE
    PlaybackFailure.Timeout -> FALLBACK_REASON_TIMEOUT
    PlaybackFailure.NotReady -> FALLBACK_REASON_NOT_READY
    PlaybackFailure.DeviceStalled -> FALLBACK_REASON_DEVICE_STALLED
    PlaybackFailure.DownloadFailed -> FALLBACK_REASON_DOWNLOAD
    PlaybackFailure.DownloadIncomplete -> FALLBACK_REASON_INCOMPLETE
}

internal fun ApplicationState.sourcesBanner(): String? =
    bestMatch?.takeIf { it.exhausted }?.let {
        if (it.reuseContext != null) "No matching source could start. Choose a source."
        else failedSourcesNotice(it.failed.size)
    }

internal fun ApplicationState.failedSources(): List<String> = (bestMatch?.failed.orEmpty() + failedOpens).distinct()

internal fun ApplicationState.nextFallbackSource(): SourceCandidate? {
    val excluded = failedSources().toMutableSet()
    val playing = playingSource
    fun excludedSource(source: SourceCandidate): Boolean = source.id in excluded || playing?.let { source.playsSameRelease(it) } == true
    val ordered = if (sourceGroups.bestMatches.isEmpty()) sources else {
        val members = sourceGroups.bestMatches.toSet()
        sources.filter { it.id in members } + sources.filter { it.id !in members }
    }
    return ordered.firstOrNull { !excludedSource(it) && !it.failsHardFilter() }
        ?: ordered.firstOrNull { !excludedSource(it) }
}

// No original language reaches the client yet, so only a named preference can prove a track is missing.
internal fun missingAudioNotice(preferred: String?, tracks: PlaybackTracks): String? {
    val language = languageCode(preferred) ?: return null
    val reported = tracks.audio.map { languageCode(it.language) }
    if (reported.isEmpty() || null in reported || language in reported) return null
    return "This source has no ${languageName(language)} audio."
}
