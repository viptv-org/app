@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package org.viptv.app.player

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.viptv.app.player.FilmFile.pictureAt
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.error
import platform.AVFoundation.muted
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.tracks
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSRunLoop
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.timeIntervalSinceNow
import platform.Foundation.writeToFile

class FirstPictureTest {
    private val facts = mutableListOf<PlayerFact>()
    private val files = mutableListOf<String>()

    @AfterTest fun removeFiles() = files.forEach { NSFileManager.defaultManager.removeItemAtPath(it, null) }

    @Test fun theFirstPictureIsTheOneAtThePlace() = bothWays(saved("film.mp4", FilmFile.of()), startMillis = 60_000) {
        waitFor { presented }
        assertAt(60_000)
    }

    @Test fun aStartFromTheBeginningHasItsPictureToo() = bothWays(saved("film.mp4", FilmFile.of()), startMillis = 0) {
        waitFor { presented }
        assertAt(0)
    }

    @Test fun aSourceThatGoesSilentOnTheWayHasNoPictureUntilItSendsThePlace() = FilmFile.of().let { film ->
        FilmServer(film).use { server ->
            bothWays(server.address, startMillis = 60_000, before = { server.silentFrom = film.pictureAt(30) }) {
                assertSilent()
                server.silentFrom = film.size
                waitFor { presented }
                assertAt(60_000)
            }
        }
    }

    @Test fun aSkipIntoSilenceWaitsForItsPicture() = FilmFile.of().let { film ->
        FilmServer(film, pieceMicros = TEN_TIMES_AS_FAST).use { server ->
            bothWays(server.address, startMillis = 0, before = { server.silentFrom = film.size }) {
                waitFor { presented }
                server.silentFrom = film.pictureAt(30)
                facts.clear()
                session.seekTo(60_000) { }
                assertSilent()
                server.silentFrom = film.size
                waitFor { presented }
                assertAt(60_000)
            }
        }
    }

    // Simulators on the build machines cannot play sound, but a file that fails there still lists its tracks.
    @Test fun onlyAFileThatListsNoPictureStartsWithItsSound() = listOf(
        FilmFile.of(picture = null, sound = true) to true,
        FilmFile.of(picture = "zzzz", sound = true) to false,
        FilmFile.of(sound = true) to false,
        FilmFile.of() to false,
    ).forEach { (film, soundOnly) ->
        bothWays(saved("film.mp4", film), startMillis = 0) {
            waitFor { player.currentItem?.tracks.orEmpty().isNotEmpty() }
            assertEquals(soundOnly, player.currentItem?.soundOnly, "$this")
        }
    }

    @Test fun aPictureThisDeviceCannotDecodeNeverCounts() = bothWays(saved("film.mp4", FilmFile.of(picture = "zzzz", sound = true)), startMillis = 0) {
        spin(SILENCE) { false }
        assertTrue(!presented, "$this")
    }

    private inner class Playing(val session: AVSessionPlayer, val player: AVPlayer, val video: AVPlayerLayer, val paused: Boolean) {
        val presented get() = facts.any { it is PlayerFact.Presentation }

        fun waitFor(condition: () -> Boolean) = assertTrue(spin(PATIENCE, condition), "$this")

        fun assertSilent() {
            spin(SILENCE) { presented }
            assertTrue(!presented && facts.none { it is PlayerFact.Progress }, "$this")
        }

        fun assertAt(positionMillis: Long) {
            val first = facts.filterIsInstance<PlayerFact.Progress>().first().positionMillis
            assertTrue(first in positionMillis..positionMillis + 1_000 && facts.indexOfFirst { it is PlayerFact.Progress } < facts.indexOfFirst { it is PlayerFact.Presentation }, "$this")
            assertEquals(false, PlayerFact.Failed in facts, "$this")
        }

        override fun toString() = "paused=$paused at=${CMTimeGetSeconds(player.currentTime())} control=${player.timeControlStatus} " +
            "item=${player.currentItem?.status} ${player.currentItem?.error} ready=${video.readyForDisplay} facts=${facts.take(12)}"
    }

    private fun bothWays(address: String, startMillis: Long, before: () -> Unit = {}, check: Playing.() -> Unit) = listOf(false, true).forEach { paused ->
        before()
        facts.clear()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val player = AVPlayer().apply { muted = true }
        val video = AVPlayerLayer().apply { setFrame(CGRectMake(0.0, 0.0, 64.0, 64.0)) }
        val session = AVSessionPlayer(PlaybackInput("id", address, positionMillis = startMillis), player, video, PlayerPicture(FakePictureWindow()), FakeExternalSignal(), scope) { facts += it }
        try {
            session.start()
            session.showVideo(true)
            if (!paused) session.play(1.0)
            Playing(session, player, video, paused).check()
        } finally { session.close() }
    }

    private fun spin(seconds: Double, condition: () -> Boolean): Boolean {
        val end = NSDate.dateWithTimeIntervalSinceNow(seconds)
        while (!condition()) {
            if (end.timeIntervalSinceNow < 0) return false
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        }
        return true
    }

    private fun saved(name: String, content: ByteArray): String {
        val path = NSTemporaryDirectory() + NSUUID().UUIDString + name
        content.usePinned { NSData.create(bytes = it.addressOf(0), length = content.size.toULong()) }.writeToFile(path, atomically = true)
        files += path
        return checkNotNull(NSURL.fileURLWithPath(path).absoluteString)
    }
}

private const val PATIENCE = 20.0
private const val SILENCE = 4.0
private const val TEN_TIMES_AS_FAST = 80_000u
