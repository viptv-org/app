package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.avi.AviExtractor
import kotlin.math.roundToLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.viptv.app.RecordedList
import org.viptv.app.downloads.AviFile
import org.viptv.app.downloads.aviIndex

@UnstableApi
class AviPartsTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()
    private val heard by lazy(::HeardSeconds)

    @Test fun everyPartPlaysInOneGo() = bothWays(AviFile(60, 60).bytes, startMillis = 0) {
        ends()
        assertEquals((0..119).toList(), heard.all())
    }

    @Test fun aStartInALaterPartPlaysFromThereToTheEnd() = bothWays(AviFile(60, 60).bytes, startMillis = 90_000) {
        assertEquals(90_000, player.currentPosition)
        ends()
        assertEquals((90..119).toList(), heard.all())
    }

    @Test fun aSkipReachesEveryPart() = bothWays(AviFile(60, 60, 60).bytes, startMillis = 5_000) {
        for (second in listOf(100, 10, 170, 59, 60, 121)) {
            heard.forget()
            seeks(second * 1_000L)
            playsTo(second * 1_000L + 3_000)
            player.pause()
            assertEquals((second..second + 3).toList(), heard.all().run { drop(lastIndexOf(second)) }.take(4), "$second")
        }
    }

    @Test fun aPartWithoutAnIndexIsPlayedButNotSkippedFarInto() = bothWays(AviFile(60, 300, indexedParts = 1).bytes, startMillis = 50_000) {
        playsTo(70_000)
        player.pause()
        assertEquals((50..70).toList(), heard.all().take(21))
        seeks(150_000)
        seeks(20_000)
        input.place.sought(300_000, chosen = true)
        asks(PlayerCommand.Seek(300_000))
        assertTrue(PlayerFact.ControlFailed(PlaybackControl.Seek) in facts.snapshot())
        assertTrue(player.currentPosition in 20_000..21_000, "${player.currentPosition}")
    }

    @Test fun aStartThatAPartWithoutAnIndexCannotReachKeepsThePlace() = bothWays(AviFile(60, 300, indexedParts = 1).bytes, startMillis = 300_000) {
        assertEquals(0, player.currentPosition)
        assertEquals(300_000, input.place.toReopen(PlayerFact.Progress(500, null)))
        assertTrue(lines.snapshot().any { it.startsWith("container=") && "seekable=false" in it }, "${lines.snapshot()}")
    }

    @Test fun aLaterPartThatIsCutPlaysToItsCutAndIsNotFinished() = bothWays(AviFile(60, 180).cutAt(100), startMillis = 50_000) {
        playsUntil { stopped() != null }
        assertEquals((50..99).toList(), heard.all())
        assertTrue(checkNotNull(stopped()) in 98_000..101_000, "${facts.snapshot().takeLast(5)}")
        assertFalse(PlayerFact.Status("Ended") in facts.snapshot())
    }

    @Test fun aSkipBehindTheCutIsNotFinishedEither() = bothWays(AviFile(60, 180).cutAt(100), startMillis = 50_000) {
        asks(PlayerCommand.Seek(150_000))
        playsUntil { stopped() != null }
        assertTrue(checkNotNull(stopped()) in 98_000..151_000, "${facts.snapshot().takeLast(5)}")
        assertFalse(PlayerFact.Status("Ended") in facts.snapshot())
    }

    @Test fun picturesAndSoundOfEveryPartComeOnceInTheirPlace() {
        for (film in listOf(AviFile(60, 45, 30, picture = true), AviFile(60, 45, 30, picture = true, indexedParts = 1), AviFile(60, 45, 30, picture = true, listsParts = false))) {
            val read = Read(film.bytes)
            val all = read.through()
            assertEquals(film.samples.filter { it.stream == 1 }.map { Read.Sample(1, it.micros(), true) }, all.filter { it.track == 1 })
            assertEquals(film.samples.filter { it.stream == 0 }.map { it.micros() }, all.filter { it.track == 0 }.map { it.timeUs })
            val place = read.places.getSeekPoints(97_000_000).first
            val rest = read.from(place.position, 97_000_000)
            assertEquals(all.takeLast(rest.size), rest)
            assertTrue(rest.first { it.track == 0 }.let { it.keyframe && it.timeUs <= 97_000_000 })
        }
        val listed = AviFile(60, 45, 30, picture = true)
        assertEquals(listed.samples.map { it.keyframe }, Read(listed.bytes).through().map { it.keyframe })
    }

    @Test fun anOrdinaryAviIsLeftToMedia3() {
        val film = AviFile(60, picture = true).bytes
        val plain = Read(film, parts = false).through()
        assertTrue(plain.size == 300)
        assertEquals(plain, Read(film).through())
    }

    private fun AviFile.Sample.micros() = (second * 1_000_000).roundToLong()

    private fun bothWays(film: ByteArray, startMillis: Long, check: Playing.() -> Unit) {
        val wrong = LocalServer(mapOf("film.avi" to film)).use { server ->
            mapOf("download" to Uri.fromFile(folder.newFile("film.avi").apply { writeBytes(film) }).toString(), "stream" to server.address("film.avi")).mapNotNull { (name, address) ->
                facts.clear()
                lines.clear()
                heard.forget()
                runCatching { plays(address, startMillis, check) }.exceptionOrNull()?.let { "$name: ${it.message}" }
            }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n", prefix = "\n"))
    }

    private fun Playing.ends() {
        player.play()
        idleUntil(seconds = 40, stepMillis = 250) { session.progress(); stopped() != null || PlayerFact.Status("Ended") in facts.snapshot() }
        assertEquals(null, stopped())
        assertTrue(facts.snapshot().filterIsInstance<PlayerFact.Progress>().last().positionMillis in 118_000..121_000, "${facts.snapshot().takeLast(5)}")
    }

    private fun stopped(): Long? = facts.snapshot().run {
        filterIsInstance<PlayerFact.CutShort>().firstOrNull()?.endMillis ?: if (PlayerFact.Failed in this) filterIsInstance<PlayerFact.Progress>().last().positionMillis else null
    }
}

@UnstableApi
private class Read(private val film: ByteArray, parts: Boolean = true) : ExtractorOutput {
    data class Sample(val track: Int, val timeUs: Long, val keyframe: Boolean)

    private val samples = RecordedList<Sample>()
    lateinit var places: SeekMap
    private val extractor: Extractor = AviExtractor().let { plain ->
        if (parts) AviPlaces(startUs = 0).over(plain) { length, tracks -> runBlocking { aviIndex({ at, count -> film.copyOfRange(at.toInt(), minOf(at + count, length).toInt()) }, length, tracks) } } else plain
    }.also { it.init(this) }

    fun through(): List<Sample> = read(0)

    fun from(position: Long, timeUs: Long): List<Sample> {
        extractor.seek(position, timeUs)
        return read(position)
    }

    private fun read(from: Long): List<Sample> {
        samples.clear()
        val next = PositionHolder().apply { position = from }
        while (true) {
            var at = next.position.toInt()
            val input = DefaultExtractorInput({ buffer, offset, length ->
                val count = minOf(length, film.size - at)
                if (count <= 0) C.RESULT_END_OF_INPUT else count.also { film.copyInto(buffer, offset, at, at + it); at += it }
            }, next.position, film.size.toLong())
            var result = Extractor.RESULT_CONTINUE
            while (result == Extractor.RESULT_CONTINUE) result = extractor.read(input, next)
            if (result == Extractor.RESULT_END_OF_INPUT) return samples.snapshot()
        }
    }

    override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
        private val data = DiscardingTrackOutput()
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = data.sampleData(input, length, allowEndOfInput, sampleDataPart)
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            samples += Sample(id, timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0)
        }
    }
    override fun endTracks() = Unit
    override fun seekMap(seekMap: SeekMap) { places = seekMap }
}
