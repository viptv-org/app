package org.viptv.app.player

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.net.Uri
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class DeviceFailureTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var decoder: FailingDecoder

    private lateinit var output: FailingSoundOutput

    @Before fun failingDevice() { decoder = FailingDecoder(); output = FailingSoundOutput() }

    @Test fun aDecoderThatFailsOncePlaysOnAtTheSamePlace() {
        for (index in listOf(Index.Listed, Index.None)) opens(long(index)) {
            playsTo(62_000)
            decoder.fails()
            playsUntil { restarts().isNotEmpty() }
            val place = restarts().single()
            assertTrue(place >= 62_000, "$place")
            playsTo(place + 5_000)
            assertTrue(positions().zipWithNext().all { (before, after) -> after > before - 1_000 }, "$index: ${positions()}")
            assertEquals(1, restarts().size, "$index")
            assertTrue(failures().isEmpty(), "$index: ${failures()}")
            lines.clear(); facts.clear()
        }
    }

    @Test fun aSecondFailureAtThatPlaceIsTheDevice() = opens(long(), fails = true) {
        playsTo(62_000)
        decoder.fails(times = 100)
        playsUntil { failures().isNotEmpty() }
        repeat(20) { settles() }
        assertEquals(listOf<PlayerFact>(PlayerFact.Stuck), failures())
        assertEquals(1, restarts().size, "${restarts()}")
        assertEquals("ERROR_CODE_DECODING_FAILED", input.failureDetail?.code)
        assertTrue(positions().last() >= 62_000, "${positions().takeLast(5)}")
    }

    @Test fun aLaterPlaceGetsItsOwnRestart() = opens(long()) {
        playsTo(62_000)
        repeat(2) { earlier ->
            decoder.fails()
            playsUntil { restarts().size == earlier + 1 }
            playsTo(restarts().last() + 12_000)
        }
        assertTrue(failures().isEmpty(), "${failures()}")
    }

    @Test fun aDecoderThatNeverWorkedIsTheSource() {
        decoder.fails(times = 100)
        opens(film(Index.Listed), fails = true, ready = false) {
            playsUntil { failures().isNotEmpty() }
            repeat(20) { settles() }
            assertEquals(listOf<PlayerFact>(PlayerFact.Undecodable), failures())
            assertTrue(restarts().isEmpty(), "${restarts()}")
        }
    }

    @Test fun aDecoderTakenAwayBeforeThePictureMovedStartsAgain() {
        decoder.fails(code = MediaCodec.CodecException.ERROR_RECLAIMED)
        opens(film(Index.Listed), ready = false) {
            playsTo(63_000)
            assertEquals(listOf(60_000L), restarts())
            assertTrue(failures().isEmpty(), "${failures()}")
        }
    }

    @Test fun aPausedFilmTakesTheDecoderBackOnlyWithPlay() = opens(film(Index.Listed)) {
        playsTo(62_000)
        repeat(3) { earlier ->
            losesTheDecoderWhilePaused()
            assertEquals(earlier, restarts().size)
            playsTo(31_000)
            assertEquals(List(earlier + 1) { 30_000L }, restarts())
        }
        assertTrue(failures().isEmpty(), "${failures()}")
    }

    @Test fun aPausedFilmTakesTheDecoderBackForAnotherPlace() = opens(film(Index.Listed)) {
        playsTo(62_000)
        losesTheDecoderWhilePaused()
        seeks(90_000)
        assertFalse(player.playWhenReady)
        assertTrue(failures().isEmpty(), "${failures()}")
    }

    @Test fun aPausedFilmShowsItsPictureAgainWhenTheViewerComesBack() = opens(film(Index.Listed)) {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            player.setVideoSurface(surface)
            playsTo(62_000)
            player.clearVideoSurface()
            losesTheDecoderWhilePaused()
            player.setVideoSurface(surface)
            lands(30_000)
            assertFalse(player.playWhenReady)
            assertTrue(failures().isEmpty(), "${failures()}")
        } finally { player.clearVideoSurface(); surface.release(); texture.release() }
    }

    @Test fun aDownloadThatIsDamagedThereIsNotTheDevice() = opens(damaged(60..62), startMillis = 57_000, fails = true) {
        playsTo(58_500)
        failsAfterASkipTo(55)
        playsUntil { failures().isNotEmpty() }
        assertEquals(listOf<PlayerFact>(PlayerFact.Undecodable), failures())
        assertTrue(restarts().isEmpty(), "${restarts()}")
    }

    @Test fun aDownloadThatIsDamagedFarAwayStartsAgain() = opens(damaged(100..102), startMillis = 57_000) {
        playsTo(58_500)
        failsAfterASkipTo(55)
        playsUntil { restarts().isNotEmpty() }
        assertEquals(listOf(55_000L), restarts())
        playsTo(60_000)
        assertTrue(failures().isEmpty(), "${failures()}")
    }

    @Test fun aLiveChannelReconnectsInstead() = opens(long(), startMillis = 0, live = true, fails = true) {
        playsTo(2_000)
        decoder.fails()
        playsUntil { failures().isNotEmpty() }
        assertEquals(listOf<PlayerFact>(PlayerFact.Stuck), failures())
        assertTrue(restarts().isEmpty(), "${restarts()}")
    }

    @Test fun aSoundOutputThatFailsOncePlaysOnAtTheSamePlace() = opens(long()) {
        playsTo(62_000)
        output.fails()
        playsUntil { restarts().isNotEmpty() }
        val place = restarts().single()
        assertTrue(place >= 62_000, "$place")
        playsTo(place + 5_000)
        assertTrue(positions().zipWithNext().all { (before, after) -> after > before - 1_000 }, "${positions()}")
        assertTrue(failures().isEmpty(), "${failures()}")
    }

    @Test fun aSoundOutputThatFailsAgainThereIsTheDevice() = opens(long(), fails = true) {
        playsTo(62_000)
        output.fails(times = 100)
        playsUntil { failures().isNotEmpty() }
        repeat(20) { settles() }
        assertEquals(listOf<PlayerFact>(PlayerFact.Stuck), failures())
        assertEquals(1, restarts().size, "${restarts()}")
        assertEquals("ERROR_CODE_AUDIO_TRACK_WRITE_FAILED", input.failureDetail?.code)
    }

    @Test fun aSoundOutputThatNeverWorkedStaysWithTheSource() {
        output.fails(times = 100)
        opens(film(Index.Listed), fails = true, ready = false) {
            repeat(20) { settles() }
            playsUntil { failures().isNotEmpty() }
            repeat(20) { settles() }
            assertEquals(listOf<PlayerFact>(PlayerFact.Failed), failures())
            assertTrue(restarts().isEmpty(), "${restarts()}")
        }
    }

    private fun Playing.failsAfterASkipTo(second: Int, code: Int = 0) {
        decoder.fails(second = second, code = code)
        asks(PlayerCommand.Seek(second * 1_000L))
    }

    private fun Playing.losesTheDecoderWhilePaused() {
        player.pause()
        failsAfterASkipTo(30, MediaCodec.CodecException.ERROR_RECLAIMED)
        idleUntil { player.playerError != null }
        repeat(5) { settles() }
        assertEquals(30_000, player.currentPosition)
        assertTrue(failures().isEmpty(), "${failures()}")
    }

    private fun Playing.settles() { var turns = 0; idleUntil { session.progress(); turns++ > 0 } }

    // The simulated player decodes far ahead of the clock: a short film is decoded to its end before the decoder can fail.
    private fun long(index: Index = Index.Listed) = film(index, headerMillis = LONG_SECONDS * 1_000, seconds = LONG_SECONDS)
    private fun damaged(seconds: IntRange) = film(Index.None, filled = true, zeroedSeconds = seconds)

    private fun opens(content: ByteArray, startMillis: Long = 60_000, fails: Boolean = false, live: Boolean = false, ready: Boolean = true, check: Playing.() -> Unit) =
        opens(Uri.fromFile(folder.root.resolve("film.mkv").apply { writeBytes(content) }).toString(), startMillis, fails = fails, live = live) {
            if (ready) ready()
            check()
        }

    private fun positions() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().map { it.positionMillis }
}

private const val LONG_SECONDS = 1_800
