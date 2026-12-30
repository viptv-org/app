package org.viptv.app.state

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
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

internal class BestMatchClock(private val time: TimeSource = TimeSource.Monotonic) {
    class Timers(val scope: CoroutineScope, val graceMillis: Long, val capMillis: Long, val wake: () -> Unit)

    private val lock = SynchronizedObject()
    private var eligibleSince: TimeMark? = null
    private var fullSince: TimeMark? = null
    private var fullTargetId: String? = null
    private var timers: Timers? = null
    private val jobs = mutableListOf<Job>()
    private var graceAfterEligible = false
    private var capReached = false
    private var fullGraceDone = false

    fun copy() = synchronized(lock) {
        BestMatchClock(time).also { it.eligibleSince = eligibleSince; it.fullSince = fullSince; it.fullTargetId = fullTargetId }
    }

    fun arm(timers: Timers) = synchronized(lock) {
        this.timers = timers
        eligibleSince?.let(::armEligible)
        fullSince?.let(::armFull)
    }

    fun cancel() {
        val cancelled = synchronized(lock) { jobs.toList().also { jobs.clear() } }
        cancelled.forEach { it.cancel() }
    }

    fun observe(ranked: RankedSources) {
        val target = ranked.autoplayTarget() ?: return
        synchronized(lock) {
            if (eligibleSince == null) armEligible(time.markNow().also { eligibleSince = it })
            if (!ranked.bestMatchFullyMatches) return
            if (fullSince == null) armFull(time.markNow().also { fullSince = it })
            fullTargetId = target.id
        }
    }

    fun due(ranked: RankedSources, preferredHeight: Int?, discoveryComplete: Boolean): SourceCandidate? = synchronized(lock) {
        val full = fullTargetId?.let { id -> ranked.rows.firstOrNull { it.id == id } }
        val best = ranked.autoplayTarget()
        if (discoveryComplete) return full ?: best
        if (fullSince != null) return full?.takeIf { fullGraceDone }
        if (eligibleSince == null) return null
        if (graceAfterEligible) ranked.instantTarget(preferredHeight)?.let { return it }
        return best?.takeIf { capReached }
    }

    private fun armEligible(mark: TimeMark) {
        val timers = timers ?: return
        after(mark, timers.graceMillis) { graceAfterEligible = true }
        after(mark, timers.capMillis) { capReached = true }
    }

    private fun armFull(mark: TimeMark) {
        val timers = timers ?: return
        after(mark, timers.graceMillis) { fullGraceDone = true }
    }

    private fun after(mark: TimeMark, millis: Long, done: () -> Unit) {
        val timers = timers ?: return
        val remaining = millis.milliseconds - mark.elapsedNow()
        if (remaining <= Duration.ZERO) { done(); return }
        jobs += timers.scope.launch { delay(remaining); synchronized(lock) { done() }; timers.wake() }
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
    operation: String? = null, status: Int? = null, detail: String? = null, nativeRetry: NativeTorrentRetry? = null) {
    if (input != null && declaredFailure?.input === input) return
    if (input?.live == true && mutable.value.playback === input && !firstFrameSeen)
        input.tvPlaybackAttempt?.startupFailed()
    val native = nativeRetry ?: input?.let(::nativeTorrentRetry)
    if (native == null && recoverLive(origin, input, operation, status)) return
    if (!declarePlaybackFailure(origin, input, operation, status, detail, nativeRetry = native)) return
    if (!firstFrameSeen && input != null && rollbackEpisodeSwitch(input)) return
    if (native != null && input != null) clearBestMatchSession()
    if (origin == PlaybackFailureOrigin.DeviceStall) {
        updateState { it.copy(playbackFailure = origin.failure, paused = true) }
        return
    }
    val download = input?.downloadId() != null
    if (download && streamInsteadOfDownload(origin, input)) return
    val cause = if (download) origin.downloadFailure else origin.failure
    val reason = cause.reason
    val session = mutable.value.bestMatch
    val playing = session?.playingId
    val failedId = playing ?: mutable.value.playingSource?.id
    val started = (firstFrameSeen || input?.viewing?.shown == true) && origin != PlaybackFailureOrigin.StandIn
    val desktopLocal = desktopLocalPlayback(mutable.value.playingSource)
    val deviceOnly = desktopLocal || native != null
    if (session == null || playing == null || started || session.exhausted) {
        updateState { state ->
            val failed = if (failedId != null) (state.failedOpens + failedId).distinct() else state.failedOpens
            state.copy(playbackFailure = cause, failedOpens = failed, paused = state.paused || !desktopLocal && input != null,
                openingSource = state.openingSource.takeUnless { deviceOnly },
                pendingAction = state.pendingAction.takeUnless { deviceOnly })
        }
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
        failedOpens = (it.failedOpens + playing).distinct(),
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
    if (rejectOfflinePlayerAction()) return
    val session = mutable.value.bestMatch ?: return
    val next = session.nextTarget() ?: return
    if (!completionSeen) saveProgress(false)
    updateState { it.copy(bestMatch = null, audioNotice = null) }
    openSource(mutable.value.sources.firstOrNull { it.id == next.id } ?: next, forceGateway = false, positionMillis = null, pausedAfterOpen = pausedByViewer())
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
    val liveDirect = directLiveStartup(source, input)
    if ((mutable.value.bestMatch == null && !liveDirect) || input.viewing.shown || source.delivery == "torrent") return
    startDeadlineJob = scope.launch {
        delay(if (liveDirect) liveDirectStartMillis else startDeadlineMillis)
        if (mutable.value.playback === input && !firstFrameSeen && (liveDirect && playbackPlatform == ClientPlatform.Web || !startHeldByDevice())) startFailed(PlaybackFailureOrigin.StartTimeout, input)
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
    openSource(source, forceGateway = false, positionMillis = if (startOver) 0L else null, pausedAfterOpen = pausedByViewer())
}

private fun ApplicationController.exhaustFallback(session: BestMatchSession) {
    fallbackJob?.cancel(); fallbackJob = null
    playbackSegmentsJob?.cancel()
    releaseRemotePlayback()
    updateState { it.copy(bestMatch = session.copy(exhausted = true), failedOpens = (it.failedOpens + session.failed).distinct(),
        fallbackNotice = null, audioNotice = null,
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
    updateState { it.copy(bestMatch = session.copy(expanded = true), failedOpens = (it.failedOpens + session.failed).distinct(),
        findingSources = true, openingSource = null) }
    fallbackJob?.cancel()
    fallbackJob = scope.launch {
        try {
            val outcome = device?.discoverSources(profile, card, context)
                ?: requireNotNull(remote).sources(card, reuse = context.reuse, device = context.device, excludePreferred = true)
            val ranked = device?.rankSources(profile, outcome.candidates, context)
                ?: requireNotNull(remote).rankSources(profile, outcome.candidates, context)
            if (operation != generation || mutable.value.selectedProfile != profile) return@launch
            if (sourcesManualSelection || sourcesScrolled || sourceMemory.revision != memoryRevision) {
                updateState { it.withSourceList(card, ranked.rows, ranked.groups, complete = true).copy(findingSources = false, screen = Screen.Sources) }
                return@launch
            }
            val after = session.copy(ranked = ranked.orderedStartCandidates(memory = true), expanded = true, reuseAudioLanguages = ranked.reuseAudioLanguages)
            val target = after.nextTarget()
            updateState { it.withSourceList(card, ranked.rows, ranked.groups, complete = true).copy(findingSources = false) }
            if (target == null) { exhaustFallback(after); return@launch }
            val notice = BestMatchFallback(FALLBACK_REASON_FAILED, target)
            updateState { it.copy(bestMatch = after.copy(attempts = after.attempts + 1, playingId = target.id), fallbackNotice = notice) }
            delay(bestMatchNoticeMillis)
            if (operation == generation && mutable.value.fallbackNotice == notice) openFallback(target)
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { if (operation == generation) exhaustFallback(session.copy(expanded = true)) }
    }
}
