package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackAwareSeekMap
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.viptv.app.RecordedList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@UnstableApi
class LocalFileSeekingTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aFileWithoutAnIndexStartsAtItsPlaceAndSeeks() = plays("film.mkv", film(Index.None)) {
        assertEquals(60_000, player.currentPosition)
        seeks(90_000)
        seeks(30_000)
        assertTrue(lines.snapshot().any { it.startsWith("local_file_seeking=NoListedCues") }, "${lines.snapshot()}")
        assertTrue(lines.snapshot().any { it.startsWith("container=video/x-matroska seekable=true") }, "${lines.snapshot()}")
    }

    @Test fun anIndexTheHeaderDoesNotListSeeksToo() = plays("film.mkv", film(Index.Unlisted)) {
        assertEquals(60_000, player.currentPosition)
        seeks(90_000)
    }

    @Test fun aHeaderThatIsFarTooShortSeeksToTheRealEnd() = plays("film.mkv", film(Index.None, headerMillis = 3_000)) {
        assertEquals(60_000, player.currentPosition)
        seeks(115_000)
        assertEquals(119_000, player.duration)
        seeks(30_000)
    }

    @Test fun anIndexThatReachesPastTheHeadersLengthGivesTheRealEnd() {
        for ((name, content) in listOf("film.mkv" to film(Index.Listed, headerMillis = 3_000), "film.mp4" to Mp4File.of(120, indexFirst = true, headerSeconds = 3)))
            plays("listed-$name", content, startMillis = 0) {
                assertTrue(player.duration in 115_000L..121_000L, "$name ${player.duration}")
                seeks(100_000)
                scope.launch { session.skip(10_000) }
                lands(110_000)
                seeks(30_000)
            }
    }

    @Test fun aSoundOnlyMp4KeepsItsLength() = plays("film.mp4", Mp4File.of(120, indexFirst = true)) {
        assertEquals(120_000, player.duration)
        seeks(115_000)
    }

    @Test fun anIndexThatOnlyRepeatsTheAskedTimeKeepsTheListedLength() {
        open class Echo : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = 120_000_000L
            override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 0))
        }
        val eachTrack = object : Echo(), TrackAwareSeekMap {
            override fun isSeekable(trackId: Int) = true
            override fun getSeekPoints(timeUs: Long, trackId: Int) = getSeekPoints(timeUs)
        }
        for (index in listOf(Echo(), eachTrack)) assertEquals(120_000_000, index.reachingTheLastIndexEntry().durationUs)
    }

    @Test fun aHeaderAFewSecondsShortKeepsItsLength() = plays("film.mkv", film(Index.Listed, headerMillis = 112_000), startMillis = 0) {
        assertEquals(112_000, player.duration)
    }

    @Test fun aSkipPastAWrongLengthThatNothingCorrectsPlaysOn() =
        plays("film.mkv", film(Index.None, filled = true, headerMillis = 3_000) + ByteArray(25 shl 20), startMillis = 0) {
            assertEquals(3_000, player.duration)
            val refusal = PlayerFact.ControlFailed(PlaybackControl.Seek)
            input.length.buffered(player.bufferedPosition)
            asks(PlayerCommand.Seek(20_000))
            assertTrue(refusal in facts.snapshot())
            assertEquals(0, player.currentPosition)
            facts.clear()
            player.play()
            idleUntil { player.currentPosition > 4_000 }
            player.pause()
            scope.launch { session.skip(10_000) }
            idleUntil { refusal in facts.snapshot() }
            assertTrue(player.currentPosition > 4_000, "${player.currentPosition}")
            seeks(1_000)
        }

    @Test fun onlyAWaitingPlayerReportsItsWork() = plays("film.mkv", film(Index.Unlisted)) {
        fun reports() = facts.snapshot().filterIsInstance<PlayerFact.Working>()
        session.progress()
        assertTrue(reports().isEmpty(), "${reports()}")
        player.seekTo(90_000)
        session.progress()
        val work = reports().single()
        assertTrue(work.loaded > 0, "$work")
        assertTrue(work.decoded != null, "$work")
        lands(90_000)
        session.progress()
        assertEquals(1, reports().size)
    }

    @Test fun aNewDragReplacesTheOneStillLookingForItsPlace() = plays("film.mkv", film(Index.None)) {
        val sought = RecordedList<Long>()
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK) sought += new.positionMs }
        })
        scope.launch { listOf(90_000L, 100_000L, 30_000L).forEach { session.command(PlayerCommand.Seek(it)) } }
        lands(30_000)
        assertEquals(listOf(30_000L), sought.snapshot())
    }

    @Test fun quickSkipsAddUp() = plays("film.mkv", film(Index.None)) {
        scope.launch { repeat(3) { session.skip(10_000) } }
        lands(90_000)
        scope.launch { session.skip(15_000); session.skip(-10_000) }
        lands(95_000)
    }

    @Test fun aJumpPastMissingBytesLands() = plays("film.mkv", film(Index.None, missingAtSecond = 100), startMillis = 0) {
        seeks(110_000)
        seeks(119_000)
        seeks(0)
    }

    @Test fun aReadErrorDuringAJumpStaysWhereItIs() = plays("film.mkv", film(Index.None)) {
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

    private fun plays(name: String, content: ByteArray, startMillis: Long = 60_000, check: Playing.() -> Unit) =
        plays(Uri.fromFile(folder.newFile(name).apply { writeBytes(content) }).toString(), startMillis, check)
}
