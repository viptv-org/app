package org.viptv.app.player

import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoTimeoutException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class Media3StuckTest {
    private fun fact(cause: Throwable?, code: Int = PlaybackException.ERROR_CODE_TIMEOUT, moved: Boolean = true) =
        media3FailureFact(PlaybackException("failed", cause, code), moved)
    private fun stuck(type: Int) = StuckPlayerException(type, 10_000)

    @Test fun aPlayerThatGivesUpOnTheDeviceIsStuck() {
        for (operation in listOf(ExoTimeoutException.TIMEOUT_OPERATION_RELEASE, ExoTimeoutException.TIMEOUT_OPERATION_SET_FOREGROUND_MODE,
            ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE)) assertEquals(PlayerFact.Stuck, fact(ExoTimeoutException(operation)), "$operation")
        for (type in listOf(StuckPlayerException.STUCK_PLAYING_NO_PROGRESS, StuckPlayerException.STUCK_SUPPRESSED))
            assertEquals(PlayerFact.Stuck, fact(stuck(type)), "$type")
    }

    @Test fun everythingElseKeepsItsReason() {
        for (type in listOf(StuckPlayerException.STUCK_BUFFERING_NOT_LOADING, StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS,
            StuckPlayerException.STUCK_PLAYING_NOT_ENDING))
            assertEquals(PlayerFact.Failed, fact(stuck(type)), "$type")
        assertEquals(PlayerFact.Failed, fact(null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
    }

    @Test fun aDecoderThatWorkedOrWasTakenAwayIsTheDevice() {
        for (code in listOf(PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)) {
            assertEquals(PlayerFact.Undecodable, fact(null, code, moved = false), "$code")
            assertEquals(PlayerFact.Stuck, fact(null, code), "$code")
        }
        for (moved in listOf(false, true))
            assertEquals(PlayerFact.Stuck, fact(null, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED, moved), "$moved")
    }

    @Test fun aSoundOutputThatWorkedIsTheDevice() {
        for (code in listOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED)) {
            assertEquals(PlayerFact.Failed, fact(null, code, moved = false), "$code")
            assertEquals(PlayerFact.Stuck, fact(null, code), "$code")
        }
    }

    @Test fun aThreadThatHangsIsSilentUntilItAnswers() {
        val thread = HandlerThread("playback").apply { start() }
        val handler = Handler(thread.looper)
        val answers = LooperAnswers()
        val held = CountDownLatch(1)
        val reached = CountDownLatch(1)
        fun settled() = CountDownLatch(1).also { done -> handler.post(done::countDown) }.await(10, TimeUnit.SECONDS)
        try {
            assertEquals(0, answers.silentMillis(thread.looper))
            assertTrue(settled())
            handler.post { reached.countDown(); held.await() }
            assertTrue(reached.await(10, TimeUnit.SECONDS))
            assertEquals(0, answers.silentMillis(thread.looper))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
            assertEquals(6_000, answers.silentMillis(thread.looper))
            held.countDown()
            assertTrue(settled())
            assertEquals(0, answers.silentMillis(thread.looper))
        } finally { held.countDown(); thread.quit() }
    }
}
