package org.viptv.app.downloads

import kotlinx.coroutines.test.runTest
import org.viptv.app.downloads.MatroskaFile.EBML
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number
import org.viptv.app.downloads.MatroskaFile.segment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MatroskaSeekingTest {
    private val film = Film(seconds = 600)

    @Test fun aFileWhoseIndexIsListedIsLeftToThePlayer() = runTest {
        assertEquals(SeekReason.ListedCues, seeking(film.file(cues = Cues.Front)).reason)
        assertEquals(SeekReason.ListedCues, seeking(film.file(cues = Cues.End)).reason)
        assertNull(seeking(film.file(cues = Cues.End)).clusters)
    }

    @Test fun aFileWithoutAUsableIndexIsSoughtByItsClusters() = runTest {
        val cases = mapOf(
            film.file(cues = Cues.None) to SeekReason.NoListedCues,
            film.file(cues = Cues.EndUnlisted) to SeekReason.NoListedCues,
            film.file(cues = Cues.EndForSoundOnly) to SeekReason.UnusableCues,
            film.file(cues = Cues.End, duration = false) to SeekReason.NoDuration,
            film.file(cues = Cues.None, clusterSizes = false) to SeekReason.NoListedCues,
            film.file(cues = Cues.None, groups = true) to SeekReason.NoListedCues,
        )
        for ((file, reason) in cases) {
            val found = seeking(file)
            assertEquals(reason, found.reason)
            for (second in listOf(0, 3, 59, 60, 61, 299, 300, 599)) assertEquals(film.keyframeAt(second), landing(file, found, second), "$reason $second s")
        }
    }

    @Test fun aCutFileIsSoughtUpToItsEnd() = runTest {
        val long = Film(seconds = 600, frameBytes = 4_000)
        val whole = long.file(cues = Cues.End)
        val cut = whole.copyOf(whole.size / 2)
        val found = seeking(cut)
        assertEquals(SeekReason.UnusableCues, found.reason)
        assertEquals(film.keyframeAt(200), landing(cut, found, 200))
        assertTrue(landing(cut, found, 599) in 280..300)
        assertEquals(600_000_000L, found.clusters?.durationUs)
    }

    @Test fun aMissingLengthComesFromTheLastBlock() = runTest {
        assertEquals(599_000_000L, seeking(film.file(cues = Cues.None, duration = false)).clusters?.durationUs)
        assertEquals(599_000_000L, seeking(film.file(cues = Cues.None, duration = false, clusterSizes = false)).clusters?.durationUs)
    }

    @Test fun aGapOrRepeatedBytesAreSteppedOver() = runTest {
        val whole = film.file(cues = Cues.None)
        val gap = whole.copyOfRange(0, whole.size / 2) + whole.copyOfRange(whole.size / 2 + 7_001, whole.size)
        val repeated = whole.copyOfRange(0, whole.size / 2) + whole.copyOfRange(whole.size / 2 - 7_001, whole.size)
        for (file in listOf(gap, repeated)) for (second in listOf(100, 500)) assertEquals(film.keyframeAt(second), landing(file, seeking(file), second))
    }

    @Test fun aTrackThatNeverMarksKeyframesLandsOnTheClusterBeforeThePlace() = runTest {
        val file = film.file(cues = Cues.None, keyframes = false)
        val place = assertNotNull(seeking(file).clusters).before(bytes(file), 300_000_000L)
        assertEquals(300, film.secondOf(file, place.offset))
    }

    @Test fun aLongFileIsSoughtWithoutReadingItAll() = runTest {
        val long = Film(seconds = 2_400, frameBytes = 2_000)
        val file = long.file(cues = Cues.None)
        val found = seeking(file)
        var read = 0L
        val source = bytes(file)
        val counted = ByteRanges { offset, count -> source.read(offset, count).also { read += it.size } }
        assertNotNull(found.clusters).before(counted, 1_700_000_000L)
        assertTrue(read < file.size / 4, "read $read of ${file.size} bytes")
    }

    @Test fun anythingElseIsNotMatroska() = runTest {
        val transport = ByteArray(4_000) { 0x47 }
        assertNull(matroskaSeeking(bytes(transport), transport.size.toLong()))
        assertNull(matroskaSeeking(bytes(ByteArray(0)), 0))
        val empty = EBML + segment(ByteArray(0))
        assertEquals(SeekReason.NoClusters, matroskaSeeking(bytes(empty), empty.size.toLong())?.reason)
    }

    private suspend fun seeking(file: ByteArray) = assertNotNull(matroskaSeeking(bytes(file), file.size.toLong()))

    private suspend fun landing(file: ByteArray, seeking: MatroskaSeeking, second: Int): Int {
        val place = assertNotNull(seeking.clusters).before(bytes(file), second * 1_000_000L)
        assertEquals(place.timeUs / 1_000_000, film.secondOf(file, place.offset).toLong())
        return (place.timeUs / 1_000_000).toInt()
    }

    private fun bytes(file: ByteArray) = ByteRanges { offset, count ->
        val from = offset.coerceAtMost(file.size.toLong()).toInt()
        file.copyOfRange(from, minOf(from + count, file.size))
    }

    private enum class Cues { None, Front, End, EndUnlisted, EndForSoundOnly }

    private class Film(private val seconds: Int, private val frameBytes: Int = 400) {
        fun keyframeAt(second: Int) = second - second % KEYFRAME_SECONDS

        fun secondOf(file: ByteArray, offset: Long): Int {
            val at = offset.toInt()
            assertEquals(0x1F43B675L, file.unsigned(at, 4))
            return file.unsigned(at + 4 + 8 + 6, 4).toInt() / 1_000
        }

        fun file(cues: Cues, duration: Boolean = true, clusterSizes: Boolean = true, groups: Boolean = false, keyframes: Boolean = true): ByteArray {
            val info = element("1549A966", element("2AD7B1", number(1_000_000, 4)) +
                (if (duration) element("4489", number((seconds * 1_000f).toRawBits(), 4)) else ByteArray(0)))
            val tracks = MatroskaFile.tracks(track(1, 1) + track(2, 2))
            val clusters = (0 until seconds).map { cluster(it, clusterSizes, groups, keyframes) }
            val starts = clusters.runningFold(0) { at, cluster -> at + cluster.size }
            fun table(from: Int, track: Int = 1) = element("1C53BB6B", (0 until seconds step KEYFRAME_SECONDS).fold(ByteArray(0)) { points, second ->
                points + element("BB", element("B3", number(second * 1_000, 4)) + element("B7", element("F7", number(track, 1)) + element("F1", number(from + starts[second], 4))))
            })
            fun list(position: Int) = element("114D9B74", element("4DBB", element("53AB", hex("1C53BB6B")) + element("53AC", number(position, 4))))
            val listed = cues != Cues.None && cues != Cues.EndUnlisted
            val opening = (if (listed) list(0).size else 0) + info.size + tracks.size
            val media = clusters.fold(Buffer(starts.last())) { buffer, cluster -> buffer.apply { add(cluster) } }.bytes
            return EBML + segment(when (cues) {
                Cues.None -> info + tracks + media
                Cues.Front -> list(opening) + info + tracks + table(opening + table(0).size) + media
                Cues.EndUnlisted -> info + tracks + media + table(opening)
                Cues.End -> list(opening + media.size) + info + tracks + media + table(opening)
                Cues.EndForSoundOnly -> list(opening + media.size) + info + tracks + media + table(opening, track = 2)
            })
        }

        private fun track(number: Int, type: Int) = element("AE", element("D7", number(number, 1)) + element("83", number(type, 1)))

        private fun cluster(second: Int, sized: Boolean, groups: Boolean, keyframes: Boolean): ByteArray {
            val keyframe = keyframes && second % KEYFRAME_SECONDS == 0
            val content = element("E7", number(second * 1_000, 4)) + block(2, keyframe = true, groups) + block(1, keyframe, groups)
            return hex("1F43B675") + (if (sized) hex("01000000") + number(content.size, 4) else hex("01FFFFFFFFFFFFFF")) + content
        }

        private fun block(track: Int, keyframe: Boolean, grouped: Boolean): ByteArray {
            val frame = ByteArray(frameBytes)
            if (!grouped) return element("A3", byteArrayOf((0x80 or track).toByte(), 0, 0, if (keyframe) 0x80.toByte() else 0) + frame)
            return element("A0", element("A1", byteArrayOf((0x80 or track).toByte(), 0, 0, 0) + frame) + (if (keyframe) ByteArray(0) else element("FB", byteArrayOf(-1))))
        }

        private class Buffer(size: Int) {
            val bytes = ByteArray(size)
            private var at = 0
            fun add(part: ByteArray) { part.copyInto(bytes, at); at += part.size }
        }
    }

    private companion object { const val KEYFRAME_SECONDS = 5 }
}
