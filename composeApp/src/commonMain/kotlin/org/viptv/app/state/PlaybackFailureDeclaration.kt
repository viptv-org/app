package org.viptv.app.state

import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.connection.NativeTorrentFailure
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.playbackTime
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.engine.wire.SourceCandidate

internal enum class PlaybackFailureOrigin(val wire: String, val failure: PlaybackFailure, val renderer: Boolean) {
    Renderer("renderer", PlaybackFailure.Failed, true),
    Undecodable("undecodable", PlaybackFailure.Undecodable, true),
    Stall("stall", PlaybackFailure.Failed, false),
    DeviceStall("stall", PlaybackFailure.DeviceStalled, false),
    StartTimeout("start_timeout", PlaybackFailure.Timeout, false),
    OpenFailed("open_failed", PlaybackFailure.Failed, false),
    ReopenFailed("open_failed", PlaybackFailure.NotReopened, false),
    StandIn("open_failed", PlaybackFailure.NotReady, false),
    DownloadIncomplete("renderer", PlaybackFailure.DownloadIncomplete, true),
}

internal val PlaybackFailureOrigin.downloadFailure: PlaybackFailure
    get() = if (failure == PlaybackFailure.Failed) PlaybackFailure.DownloadFailed else failure

internal data class PlaybackFailureRecord(val origin: PlaybackFailureOrigin, val operation: String?, val status: Int?,
    val positionMillis: Long?, val firstFrameSeen: Boolean, val playbackId: String?, val detail: String? = null)

internal class DeclaredPlaybackFailure(val origin: PlaybackFailureOrigin, val input: PlaybackInput?, val positionMillis: Long?, val paused: Boolean,
    val again: (() -> Unit)? = null, val nativeRetry: NativeTorrentRetry? = null)

internal const val PLAYBACK_FAILURES_PATH = "/api/playback-failures"

internal fun ApplicationController.declarePlaybackFailure(origin: PlaybackFailureOrigin, input: PlaybackInput?,
    operation: String? = null, status: Int? = null, detail: String? = null, paused: Boolean = pausedByViewer(), again: (() -> Unit)? = null,
    nativeRetry: NativeTorrentRetry? = null): Boolean {
    if (input != null && mutable.value.playback !== input) return false
    if (nativeRetry != null) cancelLiveRecovery()
    startDeadlineJob?.cancel(); startDeadlineJob = null
    cancelPlaybackStall()
    val record = playbackFailureRecord(origin, input, operation, status).let { if (detail != null) it.copy(detail = detail) else it }
    declaredFailure = DeclaredPlaybackFailure(origin, input, record.positionMillis, paused, again, nativeRetry)
    if (input?.live == false) leaseWake.value++
    reportPlaybackFailure(record)
    return true
}

internal fun ApplicationController.pausedByViewer(): Boolean {
    val state = mutable.value
    val input = state.playback
    val held = input != null && (input === backgroundPlayback || input === resumeAfterRenewal || input === settingsPause)
    return state.openFailure?.paused ?: (state.paused && !state.playbackEnded && !held && declaredFailure?.paused != false)
}

internal fun ApplicationController.playbackFailureRecord(origin: PlaybackFailureOrigin, input: PlaybackInput?,
    operation: String?, status: Int?): PlaybackFailureRecord {
    val rendered = input?.failureDetail?.takeIf { origin.renderer }
    return PlaybackFailureRecord(origin, operation ?: rendered?.code, status ?: rendered?.status,
        if (input != null) lastProgress?.positionMillis else null, firstFrameSeen,
        input?.id?.takeIf { remotePlayback?.input?.id == it }, rendered?.detail)
}

@androidx.compose.runtime.Immutable
data class OpenFailure(val sourceId: String, val message: String, val positionMillis: Long? = null, val paused: Boolean = false)

internal const val OPEN_FAILURE_HEADLINE = "Couldn’t open this source"
internal const val OPEN_FAILURE_FALLBACK = "The server could not open this source."
internal const val TRY_ANOTHER_SOURCE = "Try another source"

internal fun ApplicationController.failOpen(source: SourceCandidate, error: Exception, positionMillis: Long? = null, paused: Boolean = false,
    again: (() -> Unit)? = null, nativeRetry: NativeTorrentRetry? = null): Boolean {
    if (error is RemoteFailure && error.sessionExpired) return false
    if (error is NativeTorrentFailure && error.admitted) clearBestMatchSession()
    val native = nativeRetry ?: NativeTorrentRetry(positionMillis).takeIf { error is NativeTorrentFailure }
    val failure = OpenFailure(source.id, failureMessage(error) ?: OPEN_FAILURE_FALLBACK, positionMillis, paused)
    val status = (error as? RemoteFailure)?.status
    val detail = (error as? RemoteFailure)?.detail
    val bestMatchAttempt = again == null && mutable.value.bestMatch?.playingId == source.id && !firstFrameSeen
    updateState { it.copy(openFailure = failure, failedOpens = if (again == null) (it.failedOpens + source.id).distinct() else it.failedOpens,
        openingSource = null, pendingAction = null) }
    if (bestMatchAttempt) startFailed(PlaybackFailureOrigin.OpenFailed, null, operation = error.failureOperation(), status = status, detail = detail, nativeRetry = native)
    else {
        sourceChoice = SourceChoice.None
        val origin = if (again == null) PlaybackFailureOrigin.OpenFailed else PlaybackFailureOrigin.ReopenFailed
        if (declarePlaybackFailure(origin, null, error.failureOperation(), status, detail, again = again, nativeRetry = native))
            updateState { it.copy(playbackFailure = origin.failure) }
    }
    return true
}

internal fun Exception.failureOperation(): String? = (this as? RemoteFailure)?.code ?: this::class.simpleName

internal fun ApplicationState.openFailureDescription(): String? {
    val failure = openFailure?.takeIf { playbackFailure != null } ?: return null
    val failedRow = sources.firstOrNull { it.id == failure.sourceId }
    val matches = failure.sourceId == playingSource?.id || failedRow != null && playingSource?.let { failedRow.playsSameRelease(it) } == true
    val next = failure.positionMillis?.takeIf { it > 0 }?.let { " to continue from ${playbackTime(it)}" }.orEmpty()
    val action = when {
        playbackFailure != PlaybackFailure.NotReopened -> "Choose another source."
        failure.message.contains("try again", ignoreCase = true) -> "Or choose another source$next."
        else -> "Try again, or choose another source$next."
    }
    return failure.takeIf { matches }?.let { "${it.message} $action" }
}

internal fun ApplicationController.clearDisprovedFailure(fact: PlayerFact) {
    val declared = declaredFailure ?: return
    val state = mutable.value
    val input = declared.input
    if (declared.origin.renderer || input == null || state.playback !== input || state.playbackFailure == null || state.fallbackNotice != null) return
    val advancing = when (fact) {
        is PlayerFact.Progress -> fact.positionMillis > (declared.positionMillis ?: 0L)
        is PlayerFact.Status -> fact.name == "Playing"
        else -> false
    }
    if (advancing) continueAfterFailure(input)
}

fun ApplicationController.tryPlaybackAgain() {
    val state = mutable.value
    if (state.playbackFailure == PlaybackFailure.NotReady) return retryStandIn()
    if (state.playbackFailure == PlaybackFailure.RecordingEnded) return state.playingSource?.let(::retrySource) ?: Unit
    declaredFailure?.again?.let { again -> if (!rejectOfflinePlayerAction()) again(); return }
    val input = state.playback ?: return
    val download = input.downloadId()
    when {
        download == null -> if (!rejectOfflinePlayerAction()) continueAfterFailure(input, gatewayFilmReopen(input))
        state.playbackFailure == PlaybackFailure.DownloadFailed -> playDownload(download, placeToReopen() ?: input.titlePositionMillis, pausedByViewer())
        else -> continueAfterFailure(input)
    }
}

private fun ApplicationController.continueAfterFailure(input: PlaybackInput, reopen: (() -> Unit)? = null) {
    val paused = pausedByViewer()
    declaredFailure = null
    input.reopenAt(placeToReopen(), input.preferences)
    updateState { state ->
        val playing = state.playingSource
        val cleared = state.failedOpens.filter { id ->
            id == playing?.id || state.sources.firstOrNull { it.id == id }?.let { row -> playing?.let { row.playsSameRelease(it) } } == true
        }.toSet()
        state.copy(playback = state.playback.takeIf { reopen == null }, playbackFailure = null, paused = paused, failedOpens = state.failedOpens - cleared)
    }
    if (reopen != null) reopen() else leaseWake.value++
}

internal fun ApplicationController.reportPlaybackFailure(record: PlaybackFailureRecord) {
    playbackFailureReporter?.let { return it(record) }
    val remote = connection ?: return
    scope.launch {
        try { remote.reportPlaybackFailure(record) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
}

internal suspend fun RemoteConnection.reportPlaybackFailure(record: PlaybackFailureRecord) {
    fun body(detail: Boolean) = buildJsonObject {
        put("cause", record.origin.wire)
        record.operation?.let { put("operation", it.take(64)) }
        record.status?.let { put("status", it) }
        record.positionMillis?.let { put("position_ms", it) }
        put("first_frame", record.firstFrameSeen)
        record.playbackId?.let { put("playback_id", it.take(128)) }
        if (detail) record.detail?.let(::failureDetailText)?.let { put("detail", it) }
    }
    try { call(PLAYBACK_FAILURES_PATH, HttpMethod.Post, body(detail = true)) }
    catch (rejected: RemoteFailure) {
        if (record.detail == null || rejected.status !in setOf(400, 422)) throw rejected
        call(PLAYBACK_FAILURES_PATH, HttpMethod.Post, body(detail = false))
    }
}

internal fun failureDetailText(value: String): String? =
    value.map { if (it.isLetterOrDigit() && it.code < 128 || it in "_.:/=;,-") it else '_' }.joinToString("").take(160).ifEmpty { null }
