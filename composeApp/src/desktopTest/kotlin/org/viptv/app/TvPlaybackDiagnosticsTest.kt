package org.viptv.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.app.player.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TvPlaybackDiagnosticsTest {
    @Test fun audioSnapshotsAreAttemptScopedDeduplicatedAndCappedWithoutLosingStartupFailure() = runTest {
        val lines = mutableListOf<String>()
        val diagnostics = TvPlaybackDiagnostics(backgroundScope, lines::add)
        val attempt = diagnostics.attempt()
        attempt.admitted(TvDelivery.DIRECT)
        attempt.audio(TvAudioSelection.UNKNOWN, decoderStarted = false, TvAudioOutput.UNKNOWN)
        attempt.audio(TvAudioSelection.SELECTED, decoderStarted = false, TvAudioOutput.UNKNOWN)
        attempt.audio(TvAudioSelection.NOT_SELECTED, decoderStarted = false, TvAudioOutput.UNKNOWN)
        attempt.audio(TvAudioSelection.SELECTED, decoderStarted = true, TvAudioOutput.UNKNOWN)
        repeat(20) {
            attempt.audio(TvAudioSelection.SELECTED, decoderStarted = true, TvAudioOutput.PCM)
            attempt.audio(TvAudioSelection.SELECTED, decoderStarted = false, TvAudioOutput.PASSTHROUGH)
        }
        repeat(20) { attempt.startupFailed() }
        val next = diagnostics.attempt()
        next.admitted(TvDelivery.NATIVE_TORRENT)
        next.audio(TvAudioSelection.NOT_SELECTED, decoderStarted = false, TvAudioOutput.UNKNOWN)

        assertTrue(lines.isEmpty(), "The sink must not run on the producer call stack")
        runCurrent()
        assertEquals(listOf(
            "stage=audio delivery=direct selected_audio=unknown decoder=unknown output=unknown",
            "stage=audio delivery=direct selected_audio=selected decoder=unknown output=unknown",
            "stage=audio delivery=direct selected_audio=not_selected decoder=unknown output=unknown",
            "stage=audio delivery=direct selected_audio=selected decoder=started output=unknown",
            "stage=audio delivery=direct selected_audio=selected decoder=started output=pcm",
            "stage=audio delivery=direct selected_audio=selected decoder=unknown output=passthrough",
            "stage=player_startup_failed delivery=direct selected_audio=selected decoder=unknown output=passthrough",
            "stage=audio delivery=native_torrent selected_audio=not_selected decoder=unknown output=unknown",
        ), lines.map { it.substringAfter(" ", "").substringAfter(" ", "") })
        val attempts = lines.map { it.substringAfter("attempt=").substringBefore(' ') }
        assertEquals(1, attempts.take(7).distinct().size)
        assertEquals(2, attempts.distinct().size)
    }

    @Test fun trackSelectionAndDecoderStartAreBothReportedWhenOutputStaysUnknown() = runTest {
        val lines = mutableListOf<String>()
        val attempt = TvPlaybackDiagnostics(backgroundScope, lines::add).attempt()
        attempt.admitted(TvDelivery.DIRECT)
        repeat(20) { attempt.audio(TvAudioSelection.UNKNOWN, false, TvAudioOutput.UNKNOWN) }
        repeat(20) { attempt.audio(TvAudioSelection.SELECTED, false, TvAudioOutput.UNKNOWN) }
        repeat(20) { attempt.audio(TvAudioSelection.SELECTED, true, TvAudioOutput.UNKNOWN) }
        repeat(20) {
            attempt.audio(TvAudioSelection.UNKNOWN, false, TvAudioOutput.UNKNOWN)
            attempt.audio(TvAudioSelection.SELECTED, true, TvAudioOutput.UNKNOWN)
        }
        runCurrent()
        assertEquals(listOf(
            "selected_audio=unknown decoder=unknown output=unknown",
            "selected_audio=selected decoder=unknown output=unknown",
            "selected_audio=selected decoder=started output=unknown",
        ), lines.map { it.substringAfter("delivery=direct ") })
    }

    @Test fun pendingDiagnosticsAreBoundedAndSinkFailureDoesNotStopDelivery() = runTest {
        var calls = 0
        val diagnostics = TvPlaybackDiagnostics(backgroundScope) {
            if (++calls == 1) error("synthetic sink failure")
        }
        repeat(100) { diagnostics.attempt().lookupFailed() }
        assertEquals(0, calls)
        runCurrent()
        assertEquals(32, calls)
        diagnostics.attempt().lookupFailed()
        runCurrent()
        assertEquals(33, calls)
    }
}
