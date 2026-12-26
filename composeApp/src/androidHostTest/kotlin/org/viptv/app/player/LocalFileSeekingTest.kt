package org.viptv.app.player

import android.net.Uri
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaCodecList
import org.viptv.app.RecordedList
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalFileSeekingTest {
    @get:Rule val folder = TemporaryFolder()
    private val lines = RecordedList<String>()
    private val facts = RecordedList<PlayerFact>()

    @Before fun codecs() { decodeAac() }
    @After fun forgetCodecs() { ShadowMediaCodecList.reset(); androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache() }

    @Test fun aFileWithoutAnIndexStartsAtItsPlaceAndSeeks() = plays("film.mkv", film(index = false)) {
        assertEquals(60_000, player.currentPosition)
        seeks(90_000)
        seeks(30_000)
        assertTrue(lines.snapshot().any { it.startsWith("local_file_seeking=NoListedCues") }, "${lines.snapshot()}")
        assertTrue(lines.snapshot().any { it.startsWith("container=video/x-matroska seekable=true") }, "${lines.snapshot()}")
    }

    @Test fun anIndexTheHeaderDoesNotListSeeksToo() = plays("film.mkv", film(index = true)) {
        assertEquals(60_000, player.currentPosition)
        seeks(90_000)
    }

    @Test fun onlyAWaitingPlayerReportsItsWork() = plays("film.mkv", film(index = true)) {
        fun reports() = facts.snapshot().filterIsInstance<PlayerFact.Working>()
        session.progress()
        assertTrue(reports().isEmpty(), "${reports()}")
        player.seekTo(90_000)
        session.progress()
        val work = reports().single()
        assertTrue(work.loaded >= 120 * 400, "$work")
        assertTrue(work.decoded != null, "$work")
        lands(90_000)
        session.progress()
        assertEquals(1, reports().size)
    }

    @Test fun aNewDragReplacesTheOneStillLookingForItsPlace() = plays("film.mkv", film(index = false)) {
        val sought = RecordedList<Long>()
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK) sought += new.positionMs }
        })
        scope.launch { listOf(90_000L, 100_000L, 30_000L).forEach { session.command(PlayerCommand.Seek(it)) } }
        lands(30_000)
        assertEquals(listOf(30_000L), sought.snapshot())
    }

    @Test fun quickSkipsAddUp() = plays("film.mkv", film(index = false)) {
        scope.launch { repeat(3) { session.skip(10_000) } }
        lands(90_000)
        scope.launch { session.skip(15_000); session.skip(-10_000) }
        lands(95_000)
    }

    @Test fun aJumpPastMissingBytesLands() = plays("film.mkv", film(index = false, missingAtSecond = 100), startMillis = 0) {
        seeks(110_000)
        seeks(119_000)
        seeks(0)
    }

    @Test fun aReadErrorDuringAJumpStaysWhereItIs() = plays("film.mkv", film(index = false)) {
        assertTrue(folder.root.resolve("film.mkv").delete())
        input.place.sought(90_000, chosen = true)
        asks(PlayerCommand.Seek(90_000))
        idleUntil { PlayerFact.ControlFailed(PlaybackControl.Seek) in facts.snapshot() }
        assertEquals(60_000, player.currentPosition)
        assertEquals(60_000, input.place.toReopen(PlayerFact.Progress(500, null)))
    }

    @Test fun aFileThatCannotSeekSaysSoAndStaysWhereItIs() = plays("sound.aac", unseekable()) {
        assertEquals(0, player.currentPosition)
        input.place.sought(90_000, chosen = true)
        asks(PlayerCommand.Seek(90_000))
        assertEquals(0, player.currentPosition)
        assertTrue(PlayerFact.ControlFailed(PlaybackControl.Seek) in facts.snapshot())
        assertEquals(60_000, input.place.toReopen(PlayerFact.Progress(500, null)))
        assertTrue(lines.snapshot().any { it.startsWith("container=") && "seekable=false" in it }, "${lines.snapshot()}")
    }

    private class Playing(val input: PlaybackInput, val session: AndroidPlaybackSession, val scope: CoroutineScope) {
        val player get() = session.player
        fun ready() = idleUntil { player.playbackState == Player.STATE_READY && !player.currentTracks.isEmpty }
        fun lands(positionMillis: Long) = idleUntil { player.playbackState == Player.STATE_READY && player.currentPosition == positionMillis }
        fun asks(command: PlayerCommand) {
            val asked = scope.launch { session.command(command) }
            idleUntil { asked.isCompleted }
        }
        fun seeks(positionMillis: Long) { asks(PlayerCommand.Seek(positionMillis)); lands(positionMillis) }
        fun idleUntil(condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 20_000
            while (!condition()) {
                check(System.currentTimeMillis() < deadline) { "state=${player.playbackState} at ${player.currentPosition}: ${player.playerError?.cause}" }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
            }
        }
    }

    private fun plays(name: String, content: ByteArray, startMillis: Long = 60_000, check: Playing.() -> Unit) {
        val file = folder.newFile(name).apply { writeBytes(content) }
        val scope = CoroutineScope(Dispatchers.Main)
        val input = PlaybackInput("local", Uri.fromFile(file).toString(), positionMillis = startMillis, diagnostics = { lines += it })
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it }
        try {
            session.open(paused = true)
            Playing(input, session, scope).apply { ready(); check() }
            assertNull(session.player.playerError)
        } finally { session.close(); scope.cancel() }
    }

    private fun film(index: Boolean, missingAtSecond: Int? = null): ByteArray {
        val info = element("1549A966", element("2AD7B1", number(1_000_000, 4)) + element("4489", number(120_000f.toRawBits(), 4)))
        val sound = element("D7", number(1, 1)) + element("73C5", number(1, 1)) + element("83", number(2, 1)) +
            element("86", "A_AAC".encodeToByteArray()) + element("63A2", hex("1588")) +
            element("E1", element("B5", number(8_000f.toRawBits(), 4)) + element("9F", number(1, 1)))
        val opening = info + MatroskaFile.tracks(element("AE", sound))
        // Media3 reads 1 MB between checks of its buffer, so a small film is always read up to its damage.
        val filling = if (missingAtSecond == null) ByteArray(0) else element("EC", ByteArray(40_000))
        val clusters = (0 until 120).map { second ->
            element("1F43B675", element("E7", number(second * 1_000, 4)) + element("A3", hex("81000080") + ByteArray(400)) + filling)
        }
        val starts = clusters.runningFold(opening.size) { at, cluster -> at + cluster.size }
        val cues = element("1C53BB6B", (0 until 120 step 5).fold(ByteArray(0)) { points, second ->
            points + element("BB", element("B3", number(second * 1_000, 4)) + element("B7", element("F7", number(1, 1)) + element("F1", number(starts[second], 4))))
        })
        val media = clusters.foldIndexed(opening) { second, media, cluster -> media + if (second == missingAtSecond) cluster.copyOf(cluster.size - 203) else cluster }
        return MatroskaFile.EBML + MatroskaFile.segment(media + (if (index) cues else ByteArray(0)))
    }

    private fun unseekable(): ByteArray {
        val length = 107
        val header = hex("FFF16C") + byteArrayOf(0x40, (length shr 3).toByte(), (((length and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())
        return (0 until 900).fold(ByteArray(0)) { file, _ -> file + header + ByteArray(length - header.size) }
    }
}
