package org.viptv.app.player

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPlaybackDiagnosticsTest {
    @Test fun remountOfTheSameInputReportsPcmForANewAttemptButReacquireDoesNot() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val lines = mutableListOf<String>()
        val input = PlaybackInput("fixture", "file:/unused").apply {
            tvPlaybackAttempt = TvPlaybackDiagnostics(backgroundScope, lines::add).attempt().apply { admitted(TvDelivery.DIRECT) }
        }
        val store = ViewModelStore()
        val model = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[AndroidPlaybackModel::class.java]
        fun pcm() = checkNotNull(input.tvPlaybackAttempt).audio(TvAudioSelection.SELECTED, true, TvAudioOutput.PCM)
        try {
            val first = model.acquire(context, input) { }
            first.diagnostics()
            val retained = model.acquire(context, input) { }
            assertSame(first, retained)
            retained.diagnostics()
            pcm()

            model.release(first)
            val retry = model.acquire(context, input) { }
            assertNotSame(first, retry)
            retry.diagnostics()
            pcm()
            runCurrent()

            val pattern = Regex("tv_playback attempt=([0-9a-f]{16}) stage=audio delivery=direct selected_audio=(unknown|selected) decoder=(unknown|started) output=(unknown|pcm)")
            val records = lines.map { checkNotNull(pattern.matchEntire(it)) }
            assertEquals(listOf("unknown", "pcm", "unknown", "pcm"), records.map { it.groupValues[4] })
            val ids = records.map { it.groupValues[1] }
            assertEquals(ids[0], ids[1])
            assertEquals(ids[2], ids[3])
            assertNotEquals(ids[0], ids[2])
        } finally { store.clear() }
    }
}
