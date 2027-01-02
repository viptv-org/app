package org.viptv.app.player

import java.io.ByteArrayOutputStream
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class LiveGateTest {
    private var now = 0L
    private val last = LastLivePicture()
    private val joins = mutableListOf<LiveJoin>()

    private class Passed(val bytes: ByteArray) {
        val pictures = ArrayList<Double>()
        val sound = ArrayList<Double>()
        val programmes: Int
        init {
            var tables = 0
            TransportPackets().read(bytes, 0, bytes.size) { packet ->
                if (packet.id == 0) tables++
                packet.ticks?.let { (if (packet.stream == 0xE0) pictures else sound) += it / 90_000.0 }
            }
            programmes = tables
        }
    }

    private fun shows(stream: ByteArray, until: Double? = null) {
        val times = TransportTimes().apply { read(stream, 0, stream.size) }
        last.set(until?.let { (it * 90_000).toLong() } ?: checkNotNull(times.newest), now, times.track.pictures, times.track.kept())
    }

    private fun LiveGate.brings(stream: ByteArray, times: TransportTimes, piece: Int = 50_000): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(10_000)
        fun drain() { while (true) { val count = give(buffer, 0, buffer.size); if (count == 0) return; out.write(buffer, 0, count) } }
        val packets = TransportPackets()
        for (from in stream.indices step piece) {
            packets.read(stream, from, minOf(piece, stream.size - from)) { times.seen(it); take(it) }
            drain()
        }
        ends(); drain()
        return out.toByteArray()
    }

    private fun joins(stream: ByteArray): Passed {
        val times = TransportTimes()
        return Passed(LiveGate(last, times, { now }) { joins += it }.brings(stream, times))
    }

    @Test fun oldPicturesAreLeftOutUpToTheNextFullOne() {
        shows(PictureStream.of(0.0, 40.0))
        val passed = joins(PictureStream.of(20.0, 60.0))
        assertEquals(40.0, passed.pictures.first(), 0.001)
        assertEquals(emptyList(), passed.sound.filter { it < 40.0 })
        assertTrue(passed.sound.first() < 40.1 && passed.pictures.last() > 59.9 && passed.sound.last() > 59.4)
        assertEquals(LiveJoin(-19_960, false, LiveJoinAction.Dropped, 20_000, 40), joins.single())
        assertTrue(passed.programmes >= 1)
    }

    @Test fun whatIsMissingIsAtMostOneGroupOfPictures() {
        shows(PictureStream.of(0.0, 41.0))
        val passed = joins(PictureStream.of(20.0, 60.0))
        assertEquals(44.0, passed.pictures.first(), 0.001)
        assertEquals(3_040, joins.single().missingMillis)
    }

    @Test fun aFullPictureWithoutAMarkIsFoundByItsContent() {
        shows(PictureStream.of(0.0, 40.0))
        assertEquals(40.0, joins(PictureStream.of(20.0, 60.0, marked = false)).pictures.first(), 0.001)
    }

    @Test fun newMediaPassesUntouched() {
        shows(PictureStream.of(0.0, 40.0))
        val stream = PictureStream.of(42.0, 60.0)
        assertContentEquals(stream, joins(stream).bytes)
        assertEquals(LiveJoin(2_040, false), joins.single())
    }

    @Test fun aClockThatRunsOverItsLastValueIsNoRestart() {
        shows(PictureStream.of(95_420.0, 95_440.0))
        assertEquals(95_440.0, joins(PictureStream.of(95_430.0, 95_460.0)).pictures.first(), 0.001)
        joins.clear()
        shows(PictureStream.of(95_420.0, 95_444.0))
        assertEquals((95_444.0 * 90_000).toLong().mod(1L shl 33) / 90_000.0, joins(PictureStream.of(95_430.0, 95_460.0)).pictures.first(), 0.001)
        assertEquals(LiveJoinAction.Dropped, joins.single().action)
    }

    @Test fun aRestartedClockIsPlacedByItsPictures() {
        shows(PictureStream.of(5_000.0, 5_040.0))
        val passed = joins(PictureStream.of(1.4, 41.4, content = 5_020.0))
        assertEquals(21.4, passed.pictures.first(), 0.001)
        assertEquals(LiveJoin(-19_960, true, LiveJoinAction.Dropped, 20_000, 40), joins.single())
    }

    @Test fun aRestartedClockWithNoPictureInCommonPlaysFromItsStart() {
        shows(PictureStream.of(5_000.0, 5_040.0))
        val stream = PictureStream.of(1.4, 31.4, content = 9_000.0)
        assertContentEquals(stream, joins(stream).bytes)
        assertEquals(LiveJoin(null, true, LiveJoinAction.NoMatch), joins.single())
    }

    @Test fun aServerThatEncodesAgainIsPlacedByItsClock() {
        shows(PictureStream.of(0.0, 40.0))
        assertEquals(40.0, joins(PictureStream.of(20.0, 60.0, content = 9_000.0)).pictures.first(), 0.001)
    }

    @Test fun picturesThatRepeatSayNothingAboutThePlace() {
        shows(PictureStream.of(5_000.0, 5_040.0, still = true))
        val stream = PictureStream.of(1.4, 31.4, still = true)
        assertContentEquals(stream, joins(stream).bytes)
        assertEquals(LiveJoinAction.NoMatch, joins.single().action)
    }

    @Test fun onlyOldSecondsPassNothing() {
        shows(PictureStream.of(0.0, 40.0))
        assertEquals(0, joins(PictureStream.of(10.0, 39.0)).bytes.size)
        assertEquals(LiveJoinAction.OnlyOld, joins.single().action)
    }

    @Test fun aJumpAheadAfterTheChangeIsKept() {
        shows(PictureStream.of(0.0, 40.0))
        val passed = joins(PictureStream.of(20.0, 50.0) + PictureStream.of(61.0, 70.0))
        assertEquals(listOf(40.0, 69.96), listOf(passed.pictures.first(), passed.pictures.last()).map { Math.round(it * 100) / 100.0 })
        assertEquals((10 + 9) * 25, passed.pictures.size)
    }

    @Test fun aJumpAheadInsideTheOldSecondsIsKeptToo() {
        shows(PictureStream.of(0.0, 20.0) + PictureStream.of(31.0, 40.0))
        val passed = joins(PictureStream.of(10.0, 20.0) + PictureStream.of(31.0, 60.0))
        assertEquals(40.0, passed.pictures.first(), 0.001)
    }

    @Test fun aServerThatNeverCatchesUpIsGivenUpAndTheNextOnePlays() {
        shows(PictureStream.of(0.0, 40.0))
        val times = TransportTimes()
        val gate = LiveGate(last, times, { now }) { joins += it }
        PictureStream.of(0.0, 20.0).let { stream -> TransportPackets().read(stream, 0, stream.size) { times.seen(it); gate.take(it) } }
        now += 24_000
        assertTrue(!gate.tooLate())
        now += 2_000
        assertTrue(gate.tooLate())
        assertEquals(LiveJoinAction.TooLate, joins.single().action)
        val stream = PictureStream.of(0.0, 20.0)
        assertContentEquals(stream, joins(stream).bytes)
    }

    @Test fun heldSecondsAreGivenBackWhenTheServerGoesQuiet() {
        shows(PictureStream.of(5_000.0, 5_040.0))
        val times = TransportTimes()
        val gate = LiveGate(last, times, { now }) { joins += it }
        val stream = PictureStream.of(1.4, 11.4, content = 9_000.0)
        TransportPackets().read(stream, 0, stream.size) { times.seen(it); gate.take(it) }
        assertTrue(gate.holds)
        gate.giveUp()
        val buffer = ByteArray(stream.size)
        var at = 0
        while (at < buffer.size) at += gate.give(buffer, at, buffer.size - at)
        assertContentEquals(stream, buffer)
    }

    @Test fun aPictureThatWasNeverShownIsNotLeftOut() {
        shows(PictureStream.of(0.0, 40.0), until = 30.0)
        assertEquals(32.0, joins(PictureStream.of(20.0, 60.0)).pictures.first(), 0.001)
    }

    @Test fun aChannelOfSoundAloneGoesOnAtTheNextSound() {
        shows(TransportStreamFile.steady(0 until 30))
        val passed = joins(TransportStreamFile.steady(20 until 50))
        assertTrue(passed.sound.first() - 40.0 in 0.0..0.2, "${passed.sound.first()}")
        assertEquals(0.0, passed.sound.zipWithNext().maxOf { (a, b) -> b - a } - 0.128, 0.001)
    }
}

internal object PictureStream {
    private const val PICTURES = 25
    private const val GROUP = 4 * PICTURES

    // 25 pictures a second with a full one every 4 s, and sound that arrives 0.4 s after the picture it belongs to.
    fun of(from: Double, until: Double, content: Double = from, marked: Boolean = true, still: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(TransportStreamFile.tables(0x1B))
        for (at in 0 until Math.round((until - from) * PICTURES).toInt()) {
            val picture = Math.round(content * PICTURES) + at
            val ticks = Math.round(from * 90_000) + at * 90_000L / PICTURES
            val whole = picture % GROUP == 0L
            out.write(TransportStreamFile.media(TransportStreamFile.PICTURE, 0xE0, ticks, mark = whole && marked, body = byteArrayOf(0, 0, 0, 1, 9, 0x10, 0, 0, 1, if (whole) 0x65 else 0x41) +
                if (still) ByteArray(300) else Random(picture).nextBytes(300).also { bytes -> bytes.indices.forEach { if (bytes[it].toInt() == 0) bytes[it] = 1 } }))
            val heard = ticks - 36_000
            if (at % 2 == 0 && heard >= 0) out.write(TransportStreamFile.media(TransportStreamFile.SOUND, 0xC0, heard, mark = true, body = ByteArray(100) { 7 }))
        }
        return out.toByteArray()
    }
}
