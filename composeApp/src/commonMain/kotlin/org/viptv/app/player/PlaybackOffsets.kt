package org.viptv.app.player

import kotlin.math.roundToLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TimingOffsets(val audioUs: Long = 0, val subtitleUs: Long = 0)

data class OffsetSupport(val audio: Boolean = false, val subtitles: Boolean = false)

internal const val OFFSET_STEP_US = 100_000L
internal const val OFFSET_LIMIT_US = 10_000_000L
internal const val PROVIDER_SUBTITLE_LIMIT_US = 120_000_000L

internal fun clampOffset(us: Long): Long = us.coerceIn(-OFFSET_LIMIT_US, OFFSET_LIMIT_US)

internal fun clampProviderSubtitleOffset(us: Long): Long = us.coerceIn(-PROVIDER_SUBTITLE_LIMIT_US, PROVIDER_SUBTITLE_LIMIT_US)

internal fun offsetLabel(us: Long): String {
    val magnitude = (kotlin.math.abs(us).toDouble() / OFFSET_STEP_US).roundToLong()
    val sign = when { magnitude == 0L -> ""; us > 0 -> "+"; else -> "−" }
    return "$sign${magnitude / 10}.${magnitude % 10} s"
}

internal data class AudioTimingUiState(val appliedUs: Long = 0, val applying: Boolean = false, val failed: Boolean = false,
    val canUndo: Boolean = false, val scopeRevision: Long = 0)

class PlaybackOffsets internal constructor(initial: TimingOffsets, internal val subtitles: SubtitleSyncSession) {
    private val initialAudio = clampOffset(initial.audioUs)
    private var audioRevision = 0L
    private val mutableAudioRequest = MutableStateFlow(RendererTimingRequest(0L, initialAudio))
    internal val audioRequests = mutableAudioRequest.asStateFlow()
    private val mutableAudioUi = MutableStateFlow(AudioTimingUiState())
    internal val audioUi = mutableAudioUi.asStateFlow()
    private var appliedAudio = 0L
    private var audioUndo: Long? = null
    private var previousAudioUndo: Long? = null
    private var failedAudio: Long? = null
    private var audioIdentity: String? = null
    private var audioScopeRevision = 0L
    private val rememberedAudio = LinkedHashMap<String, Long>()
    internal var readAudio: (String) -> Long? = { null }
    internal var writeAudio: (String, Long?) -> Unit = { _, _ -> }
    private var audioAcknowledged = false
    private val support = MutableStateFlow(OffsetSupport())
    val supported = support.asStateFlow()

    init { if (initial.subtitleUs != 0L) subtitles.manualDelay(initial.subtitleUs) }

    val audioUs: Long get() = audioRequests.value.timing
    val subtitleUs: Long get() = subtitles.requests.value.timing.manualUs ?: 0

    fun supports(audio: Boolean, subtitles: Boolean) { support.value = OffsetSupport(audio, subtitles) }

    internal fun scopeAudio(identity: String?) {
        if (audioIdentity == identity) return
        audioIdentity = identity
        audioScopeRevision++
        val saved = identity?.let { rememberedAudio[it] ?: readAudio(it) } ?: 0
        audioUndo = null
        previousAudioUndo = null
        failedAudio = null
        appliedAudio = 0
        requestAudio(saved, force = true)
    }

    fun shiftAudio(deltaUs: Long) { adjustAudio(deltaUs) }

    internal fun adjustAudio(deltaUs: Long, newGesture: Boolean = true) {
        if (newGesture) beginAudioGesture()
        requestAudio(clampOffset(audioUs + deltaUs))
    }

    fun resetAudio() {
        beginAudioGesture()
        requestAudio(0)
    }

    internal fun undoAudio() {
        val previous = audioUndo ?: return
        audioUndo = null
        failedAudio = null
        requestAudio(previous, force = true)
    }

    internal fun retryAudio() {
        val retry = failedAudio ?: return
        beginAudioGesture()
        requestAudio(retry, force = true)
    }

    private fun beginAudioGesture() {
        previousAudioUndo = audioUndo
        audioUndo = audioUs
        failedAudio = null
    }

    internal fun audioRendered(request: RendererTimingRequest<Long>) {
        if (request != audioRequests.value || audioAcknowledged) return
        audioAcknowledged = true
        if (appliedAudio != request.timing) subtitles.audioTimingChanged()
        appliedAudio = request.timing
        audioIdentity?.let { identity ->
            rememberedAudio.remove(identity)
            if (appliedAudio != 0L) {
                rememberedAudio[identity] = appliedAudio
                if (rememberedAudio.size > 64) rememberedAudio.remove(rememberedAudio.keys.first())
            }
            writeAudio(identity, appliedAudio.takeUnless { it == 0L })
        }
        publishAudio()
    }

    internal fun audioRefused(request: RendererTimingRequest<Long>) {
        if (request != audioRequests.value || audioAcknowledged || appliedAudio == audioUs) return
        failedAudio = request.timing
        audioUndo = previousAudioUndo
        requestAudio(appliedAudio, force = true)
    }

    private fun requestAudio(value: Long, force: Boolean = false) {
        if (force || value != audioUs) {
            audioAcknowledged = false
            mutableAudioRequest.value = RendererTimingRequest(++audioRevision, value)
        }
        publishAudio()
    }

    private fun publishAudio() {
        mutableAudioUi.value = AudioTimingUiState(appliedAudio, appliedAudio != audioUs, failedAudio != null, audioUndo != null, audioScopeRevision)
    }

    fun shiftSubtitle(deltaUs: Long) { subtitles.adjustManual(deltaUs) }
    fun resetSubtitle() { subtitles.resetTiming() }
}
