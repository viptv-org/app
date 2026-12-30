package org.viptv.app.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.random.Random

internal enum class TvDelivery { UNKNOWN, DIRECT, NATIVE_TORRENT, GATEWAY, LOCAL_FILE }
internal enum class TvAudioSelection { UNKNOWN, SELECTED, NOT_SELECTED }
internal enum class TvAudioOutput { UNKNOWN, PCM, PASSTHROUGH }

private enum class TvPlaybackStage { LIVE_LOOKUP_FAILED, LIVE_ADMISSION_FAILED, PLAYER_STARTUP_FAILED, AUDIO }

internal class TvPlaybackDiagnostics(scope: CoroutineScope, write: (String) -> Unit) {
    private val pending = Channel<String>(32)

    init {
        scope.launch {
            for (line in pending) try {
                write(line)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { }
        }.invokeOnCompletion { pending.cancel() }
    }

    fun attempt() = TvPlaybackAttempt { pending.trySend(it) }
}

internal class TvPlaybackAttempt(private val offer: (String) -> Unit) {
    private data class Audio(val selection: TvAudioSelection = TvAudioSelection.UNKNOWN, val decoderStarted: Boolean = false,
        val output: TvAudioOutput = TvAudioOutput.UNKNOWN)

    private val id = Random.nextLong().toULong().toString(16).padStart(16, '0')
    private var delivery = TvDelivery.UNKNOWN
    private var lastAudio: Audio? = null
    private val reportedSelections = mutableSetOf<TvAudioSelection>()
    private val reportedOutputs = mutableSetOf<TvAudioOutput>()
    private var decoderReported = false
    private var failureReported = false
    private var rendererAttached = false

    fun admitted(path: TvDelivery) { delivery = path }

    fun attachRenderer(): TvPlaybackAttempt {
        val attempt = if (rendererAttached || failureReported) TvPlaybackAttempt(offer).also { it.admitted(delivery) } else this
        return attempt.also { it.rendererAttached = true }
    }

    fun lookupFailed() = failure(TvPlaybackStage.LIVE_LOOKUP_FAILED)
    fun admissionFailed() = failure(TvPlaybackStage.LIVE_ADMISSION_FAILED)
    fun startupFailed() = failure(TvPlaybackStage.PLAYER_STARTUP_FAILED)

    fun audio(selection: TvAudioSelection, decoderStarted: Boolean, output: TvAudioOutput) {
        val audio = Audio(selection, decoderStarted, output)
        val previous = lastAudio
        if (audio == previous) return
        lastAudio = audio
        val newSelection = selection != TvAudioSelection.UNKNOWN && reportedSelections.add(selection)
        val newOutput = output != TvAudioOutput.UNKNOWN && reportedOutputs.add(output)
        val newDecoder = decoderStarted && !decoderReported
        if (newDecoder) decoderReported = true
        if (previous == null || newSelection || newOutput || newDecoder) report(TvPlaybackStage.AUDIO)
    }

    private fun failure(stage: TvPlaybackStage) {
        if (failureReported) return
        failureReported = true
        report(stage)
    }

    private fun report(stage: TvPlaybackStage) {
        val audio = lastAudio ?: Audio()
        val decoder = if (audio.decoderStarted) "started" else "unknown"
        offer("tv_playback attempt=$id stage=${stage.name.lowercase()} delivery=${delivery.name.lowercase()} " +
            "selected_audio=${audio.selection.name.lowercase()} decoder=$decoder output=${audio.output.name.lowercase()}")
    }
}
