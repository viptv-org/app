package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTracks
import org.viptv.engine.wire.SourceCandidate
import org.viptv.app.features.sources.CacheKind
import org.viptv.app.features.sources.cacheStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val BEST_MATCH_GRACE_MILLIS = 1_500L
internal const val BEST_MATCH_CAP_MILLIS = 5_000L
internal const val PREFERRED_SOURCE_WAIT_MILLIS = 3_000L

internal fun RankedSources.instantTarget(preferredHeight: Int?): SourceCandidate? =
    groups.bestMatches.mapNotNull { id -> rows.firstOrNull { it.id == id } }
        .filter { it.cacheStatus()?.kind == CacheKind.Instant && (preferredHeight == null || it.quality_height?.let { height -> height <= preferredHeight } == true) }
        .maxByOrNull { it.quality_height ?: 0L }

internal class BestMatchClock(
    private var eligibleSince: TimeMark? = null,
    private var fullSince: TimeMark? = null,
    private var fullTargetId: String? = null,
) {
    fun copy() = BestMatchClock(eligibleSince, fullSince, fullTargetId)

    fun observe(ranked: RankedSources) {
        val target = ranked.autoplayTarget() ?: return
        if (eligibleSince == null) eligibleSince = TimeSource.Monotonic.markNow()
        if (!ranked.bestMatchFullyMatches) return
        if (fullSince == null) fullSince = TimeSource.Monotonic.markNow()
        fullTargetId = target.id
    }

    fun due(ranked: RankedSources, preferredHeight: Int?, graceMillis: Long, capMillis: Long, discoveryComplete: Boolean): SourceCandidate? {
        val full = fullTargetId?.let { id -> ranked.rows.firstOrNull { it.id == id } }
        val best = ranked.autoplayTarget()
        if (discoveryComplete) return full ?: best
        fullSince?.let { mark -> return full?.takeIf { mark.elapsedNow() >= graceMillis.milliseconds } }
        val eligible = eligibleSince?.elapsedNow() ?: return null
        if (eligible >= graceMillis.milliseconds) ranked.instantTarget(preferredHeight)?.let { return it }
        return best?.takeIf { eligible >= capMillis.milliseconds }
    }

    fun nextCheck(graceMillis: Long, capMillis: Long): Duration? {
        val deadlines = fullSince?.let { listOf(it to graceMillis) }
            ?: eligibleSince?.let { listOf(it to graceMillis, it to capMillis) }
            ?: return null
        return deadlines.map { (mark, millis) -> millis.milliseconds - mark.elapsedNow() }.filter { it > Duration.ZERO }.minOrNull()
    }
}

internal fun ApplicationController.startBestMatch(ranked: RankedSources, target: SourceCandidate, context: RankingContext? = null, startOver: Boolean = false) {
    mutable.value.sourceTitle?.let(::completedDownloadFor)?.let { playDownload(it, startOver); return }
    val reuse = context?.takeIf { it.reuse.present && ranked.reuseSupported }
    val rows = ranked.orderedStartCandidates(reuse != null)
    val canExpand = local is PreferredSourceDiscovery || connection?.preferredSourceDiscoverySupported == true
    updateState { it.copy(bestMatch = BestMatchSession(rows, tried = listOf(target.id), playingId = target.id,
        reuseContext = reuse, reuseAudioLanguages = ranked.reuseAudioLanguages,
        expanded = ranked.discoveryPhase != "preferred" || !canExpand, startOver = startOver), fallbackNotice = null, audioNotice = null) }
    openSource(target, forceGateway = false, positionMillis = if (startOver) 0L else null)
}

internal fun ApplicationController.startFailed(origin: PlaybackFailureOrigin, input: PlaybackInput?, dolbyVision: Boolean = false,
    operation: String? = null, status: Int? = null) {
    if (recoverLive(origin, input, operation, status)) return
    if (!declarePlaybackFailure(origin, input, operation, status)) return
    if (input?.downloadId() != null && streamInsteadOfDownload(origin, input)) return
    val cause = origin.failure
    val reason = cause.reason
    val session = mutable.value.bestMatch
    val playing = session?.playingId
    if (session == null || playing == null || firstFrameSeen || session.exhausted) {
        updateState { it.copy(playbackFailure = cause, paused = it.paused || input != null) }
        return
    }
    val after = session.failed(playing, dolbyVision)
    val next = after.nextTarget()
    if (next == null && after.reuseContext != null && !after.expanded && after.attempts < BEST_MATCH_ATTEMPT_LIMIT) {
        expandRememberedSources(after); return
    }
    if (next == null || after.attempts >= BEST_MATCH_ATTEMPT_LIMIT) { exhaustFallback(after); return }
    val notice = BestMatchFallback(reason, next)
    updateState { it.copy(bestMatch = after.copy(attempts = after.attempts + 1, playingId = next.id),
        fallbackNotice = notice, playbackFailure = cause, paused = it.paused || input != null) }
    fallbackJob?.cancel()
    fallbackJob = scope.launch {
        delay(bestMatchNoticeMillis)
        if (mutable.value.fallbackNotice == notice) openFallback(next)
    }
}

fun ApplicationController.stopBestMatchFallback() {
    fallbackJob?.cancel(); fallbackJob = null
    updateState { it.copy(fallbackNotice = null, bestMatch = null, openingSource = null) }
}

fun ApplicationController.playNextSource() {
    val session = mutable.value.bestMatch ?: return
    val next = session.nextTarget() ?: return
    if (!completionSeen) saveProgress(false)
    updateState { it.copy(bestMatch = null, audioNotice = null) }
    openSource(mutable.value.sources.firstOrNull { it.id == next.id } ?: next, forceGateway = false, positionMillis = null)
}

internal fun ApplicationController.noticeMissingAudio(tracks: PlaybackTracks) {
    val state = mutable.value
    if (state.audioNotice != null || audioNoticeDismissed === state.playback) return
    val notice = missingAudioNotice(state.playback?.preferences?.preferred_audio_language, tracks) ?: return
    updateState { it.copy(audioNotice = notice) }
}

fun ApplicationController.dismissAudioNotice() {
    val state = mutable.value
    if (state.audioNotice == null) return
    audioNoticeDismissed = state.playback
    updateState { it.copy(audioNotice = null) }
}

internal fun ApplicationController.armStartDeadline(input: org.viptv.app.player.PlaybackInput, source: SourceCandidate) {
    startDeadlineJob?.cancel()
    startDeadlineJob = null
    if (mutable.value.bestMatch == null || source.delivery == "torrent") return
    startDeadlineJob = scope.launch {
        delay(startDeadlineMillis)
        if (mutable.value.playback === input && !firstFrameSeen) startFailed(PlaybackFailureOrigin.StartTimeout, input)
    }
}

internal fun ApplicationController.clearBestMatchSession() {
    fallbackJob?.cancel(); fallbackJob = null
    startDeadlineJob?.cancel(); startDeadlineJob = null
    if (mutable.value.bestMatch == null && mutable.value.fallbackNotice == null && mutable.value.audioNotice == null) return
    updateState { it.copy(bestMatch = null, fallbackNotice = null, audioNotice = null) }
}

private fun ApplicationController.openFallback(next: SourceCandidate) {
    val source = mutable.value.sources.firstOrNull { it.id == next.id } ?: next
    val startOver = mutable.value.bestMatch?.startOver == true
    updateState { it.copy(fallbackNotice = null, audioNotice = null) }
    openSource(source, forceGateway = false, positionMillis = if (startOver) 0L else null)
}

private fun ApplicationController.exhaustFallback(session: BestMatchSession) {
    fallbackJob?.cancel(); fallbackJob = null
    playbackSegmentsJob?.cancel()
    releaseRemotePlayback()
    updateState { it.copy(bestMatch = session.copy(exhausted = true), fallbackNotice = null, audioNotice = null,
        playback = null, playbackSegments = PlaybackSegments(), playingSource = null, openingSource = null, paused = false,
        presentation = null, screen = Screen.Sources, error = null, playbackFailure = null) }
    lastProgress = null
    firstFrameSeen = false
}

private fun ApplicationController.expandRememberedSources(session: BestMatchSession) {
    val state = mutable.value
    val card = state.sourceTitle ?: return
    val profile = state.selectedProfile ?: return
    val remote = connection
    val device = local
    val context = requireNotNull(session.reuseContext).copy(excludePreferred = true)
    val operation = generation
    val memoryRevision = sourceMemory.revision
    updateState { it.copy(bestMatch = session.copy(expanded = true), findingSources = true, openingSource = null) }
    fallbackJob?.cancel()
    fallbackJob = scope.launch {
        try {
            val outcome = device?.discoverSources(profile, card, context)
                ?: requireNotNull(remote).sources(card, reuse = context.reuse, device = context.device, excludePreferred = true)
            val ranked = device?.rankSources(profile, outcome.candidates, context)
                ?: requireNotNull(remote).rankSources(profile, outcome.candidates, context)
            if (operation != generation || mutable.value.selectedProfile != profile) return@launch
            if (sourcesManualSelection || sourcesScrolled || sourceMemory.revision != memoryRevision) {
                updateState { it.copy(sources = ranked.rows, sourceGroups = ranked.groups, findingSources = false, screen = Screen.Sources) }
                return@launch
            }
            val after = session.copy(ranked = ranked.orderedStartCandidates(memory = true), expanded = true, reuseAudioLanguages = ranked.reuseAudioLanguages)
            val target = after.nextTarget()
            updateState { it.copy(sources = ranked.rows, sourceGroups = ranked.groups, findingSources = false) }
            if (target == null) { exhaustFallback(after); return@launch }
            val notice = BestMatchFallback(FALLBACK_REASON_FAILED, target)
            updateState { it.copy(bestMatch = after.copy(attempts = after.attempts + 1, playingId = target.id), fallbackNotice = notice) }
            delay(bestMatchNoticeMillis)
            if (operation == generation && mutable.value.fallbackNotice == notice) openFallback(target)
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { if (operation == generation) exhaustFallback(session.copy(expanded = true)) }
    }
}
