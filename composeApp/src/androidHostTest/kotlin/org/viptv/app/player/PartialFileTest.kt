package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class PartialFileTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aCutFilePlaysToItsCutAndSaysWhereItIs() = opens(film(Index.None, cutAtSecond = 50), startMillis = 45_000) {
        ready()
        assertTrue(cuts().isEmpty(), "${cuts()}")
        playsUntil { cuts().isNotEmpty() }
        assertEquals(listOf(PlayerFact.CutShort(49_000)), cuts())
        assertTrue(player.currentPosition in 48_000..50_500, "${player.currentPosition}")
        assertFalse(player.playWhenReady)
        assertFalse(hasEnded())
    }

    @Test fun aCutFileWithAnIndexOfItsOwnEndsTheSameWay() = opens(film(Index.Listed, sized = true, cutAtSecond = 50), startMillis = 45_000) {
        ready()
        playsUntil { cuts().isNotEmpty() }
        assertEquals(listOf(PlayerFact.CutShort(49_000)), cuts())
    }

    @Test fun aSkipToJustBeforeTheCutPlaysTheLastSeconds() = opens(film(Index.None, cutAtSecond = 50), startMillis = 10_000) {
        ready()
        seeks(46_000)
        session.progress()
        assertTrue(cuts().isEmpty(), "${cuts()}")
        playsUntil { cuts().isNotEmpty() }
        assertEquals(listOf(PlayerFact.CutShort(49_000)), cuts())
    }

    @Test fun aSkipPastTheCutSaysSoAtOnce() = opens(film(Index.None, cutAtSecond = 50), startMillis = 10_000) {
        ready()
        input.place.sought(100_000, chosen = true)
        asks(PlayerCommand.Seek(100_000))
        idleUntil { session.progress(); cuts().isNotEmpty() }
        assertEquals(listOf(PlayerFact.CutShort(49_000)), cuts())
        assertEquals(100_000, input.place.cutAt(49_000))
    }

    @Test fun aStartPastTheCutSaysSoAtOnce() = opens(film(Index.None, cutAtSecond = 50), startMillis = 100_000) {
        idleUntil { session.progress(); cuts().isNotEmpty() }
        assertTrue(cuts().single().endMillis in 49_000..50_000, "${cuts()}")
    }

    @Test fun aDamagedPartIsPassedOver() = opens(film(Index.None, filled = true, zeroedSeconds = 60..62), startMillis = 57_000) {
        ready()
        playsUntil { player.currentPosition >= 65_000 }
        assertTrue(cuts().isEmpty(), "${cuts()}")
    }

    @Test fun aSkipIntoADamagedPartGoesOnBehindIt() = opens(film(Index.None, filled = true, zeroedSeconds = 60..62), startMillis = 10_000) {
        ready()
        seeks(61_000)
        playsUntil { player.currentPosition >= 65_000 }
        assertTrue(cuts().isEmpty(), "${cuts()}")
    }

    @Test fun damageWithNothingReadableBehindItIsACut() =
        opens(film(Index.None, filled = true, sized = true, zeroedSeconds = 40..119), startMillis = 37_000) {
            ready()
            playsUntil { cuts().isNotEmpty() }
            assertEquals(listOf(PlayerFact.CutShort(39_000)), cuts())
        }

    @Test fun aFileThatCanNoLongerBeOpenedStopsWithoutBeingACut() {
        noted = { if (it.startsWith("local_file_seeking=")) check(folder.root.resolve("film.mkv").delete()) }
        opens(film(Index.Listed, filled = true, sized = true, zeroedSeconds = 60..119), startMillis = 0, fails = true) {
            ready()
            player.play()
            idleUntil { player.currentPosition >= 3_000 }
            asks(PlayerCommand.Seek(70_000))
            idleUntil { PlayerFact.Failed in facts.snapshot() }
            assertTrue(cuts().isEmpty(), "${cuts()}")
            assertTrue(facts.snapshot().filterIsInstance<PlayerFact.Progress>().last().positionMillis in 69_000..71_000, "${facts.snapshot().takeLast(5)}")
        }
    }

    @Test fun aFileThatCannotBeOpenedAtASavedPlaceReportsNoPlace() {
        noted = { if (it.startsWith("opening_position_ms=")) check(folder.root.resolve("film.mkv").delete()) }
        opens(film(Index.None, filled = true, sized = true), startMillis = 60_000, fails = true) {
            idleUntil { PlayerFact.Failed in facts.snapshot() }
            assertTrue(facts.snapshot().filterIsInstance<PlayerFact.Progress>().all { it.positionMillis in 59_000..61_000 }, "${facts.snapshot().takeLast(5)}")
        }
    }

    @Test fun aFileThatCannotBeOpenedBeforeItsTimelineIsKnownReportsNoLength() {
        noted = { if (it.startsWith("opening_position_ms=")) check(folder.root.resolve("film.mkv").delete()) }
        opens(film(Index.None, filled = true, sized = true), startMillis = 0, fails = true) {
            idleUntil { PlayerFact.Failed in facts.snapshot() }
            assertTrue(facts.snapshot().filterIsInstance<PlayerFact.Progress>().isEmpty(), "${facts.snapshot().takeLast(5)}")
        }
    }

    @Test fun aLiveStreamThatCannotBeOpenedReportsNoPlace() {
        noted = { if (it.startsWith("opening_position_ms=")) check(folder.root.resolve("film.mkv").delete()) }
        opens(film(Index.None, filled = true, sized = true), startMillis = 0, fails = true, live = true) {
            idleUntil { PlayerFact.Failed in facts.snapshot() }
            assertTrue(facts.snapshot().filterIsInstance<PlayerFact.Progress>().isEmpty(), "${facts.snapshot().takeLast(5)}")
        }
    }

    @Test fun damageInAFileThatCanNoLongerBeOpenedKeepsItsOwnError() {
        val file = folder.newFile("film.mkv")
        val damage = IOException("damaged")
        val end = LocalFileEnd(file, matroska = null)
        val reader = PartialFileExtractor(Damaged(damage), end).apply { init(NoOutput) }
        assertTrue(file.delete())
        assertSame(damage, assertFailsWith<IOException> { reader.read(DefaultExtractorInput({ _, _, _ -> C.RESULT_END_OF_INPUT }, 0, C.LENGTH_UNSET.toLong()), PositionHolder()) })
        assertNull(end.reached)
    }

    @Test fun aWholeFileOfATitleListedLongerEndsNormally() =
        opens(film(Index.None), startMillis = 116_000, listedMillis = 300_000) { endsNormally(before = 121_000) }

    @Test fun aFileThatEndsShortlyBeforeItsLengthEndsNormally() =
        opens(film(Index.None, cutAtSecond = 100), startMillis = 97_000) { endsNormally(before = 101_000) }

    @Test fun aWholeFileWhoseHeaderSaysTooMuchEndsNormallyWhenItDeclaresItsSize() =
        opens(film(Index.None, headerMillis = 420_000, sized = true), startMillis = 116_000) { endsNormally(before = 121_000) }

    @Test fun withoutADeclaredSizeTooLongAHeaderCountsAsACut() = opens(film(Index.None, headerMillis = 420_000), startMillis = 116_000) {
        ready()
        playsUntil { cuts().isNotEmpty() }
        assertEquals(listOf(PlayerFact.CutShort(119_000)), cuts())
    }

    @Test fun aFileWithoutALengthEndsNormally() =
        opens(film(Index.None, headerMillis = null), startMillis = 116_000) { endsNormally(before = 121_000) }

    @Test fun aFileWithoutALengthWhoseSegmentRunsPastItsEndIsACut() =
        opens(film(Index.None, headerMillis = null, sized = true, cutAtSecond = 50), startMillis = 45_000) {
            ready()
            playsUntil { cuts().isNotEmpty() }
            assertEquals(listOf(PlayerFact.CutShort(49_000)), cuts())
        }

    private fun opens(content: ByteArray, startMillis: Long, listedMillis: Long? = null, fails: Boolean = false, live: Boolean = false, check: Playing.() -> Unit) =
        opens(Uri.fromFile(folder.newFile("film.mkv").apply { writeBytes(content) }).toString(), startMillis, listedMillis, fails, live, check)

    private fun Playing.playsUntil(condition: () -> Boolean) {
        player.play()
        idleUntil { session.progress(); condition() }
    }

    private fun Playing.endsNormally(before: Long) {
        ready()
        playsUntil(::hasEnded)
        assertTrue(cuts().isEmpty(), "${cuts()}")
        assertTrue(positions().max() < before, "${positions()}")
    }

    private fun hasEnded() = PlayerFact.Status("Ended") in facts.snapshot()
    private fun cuts() = facts.snapshot().filterIsInstance<PlayerFact.CutShort>()
    private fun positions() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().map { it.positionMillis }
}

@UnstableApi
private class Damaged(private val error: IOException) : Extractor {
    override fun sniff(input: ExtractorInput) = true
    override fun init(output: ExtractorOutput) = output.seekMap(SeekMap.Unseekable(C.TIME_UNSET))
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = throw error
    override fun seek(position: Long, timeUs: Long) = Unit
    override fun release() = Unit
}

@UnstableApi
private object NoOutput : ExtractorOutput {
    override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
    override fun endTracks() = Unit
    override fun seekMap(seekMap: SeekMap) = Unit
}
