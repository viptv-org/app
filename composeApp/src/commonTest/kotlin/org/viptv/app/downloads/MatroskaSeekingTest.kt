package org.viptv.app.downloads

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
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
            for (second in listOf(0, 3, 59, 60, 61, 299, 300, 599, 600)) assertEquals(film.keyframeAt(minOf(second, 599)), landing(file, found, second), "$reason $second s")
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

    @Test fun aHeaderThatIsFarTooShortGivesWayToTheLastBlock() = runTest {
        for (sized in listOf(true, false)) {
            val file = film.file(cues = Cues.None, clusterSizes = sized, headerSeconds = 30)
            val listed = assertNotNull(seeking(file).clusters)
            assertEquals(30_000_000L, listed.durationUs)
            val clusters = listed.reachingTheLastBlock(bytes(file), readLimit = 2L shl 20)
            assertEquals(599_000_000L, clusters.durationUs)
            for (second in listOf(0, 31, 299, 598)) assertEquals(film.keyframeAt(second), film.secondOf(file, clusters.before(bytes(file), second * 1_000_000L).offset), "$second s")
        }
    }

    @Test fun aLengthThatIsRightTooLongOrCannotBeCheckedStays() = runTest {
        val whole = film.file(cues = Cues.None)
        val short = film.file(cues = Cues.None, headerSeconds = 30)
        val cases = mapOf(
            "right" to Triple(whole, 600L, 2L shl 20),
            "short by less than a minute" to Triple(film.file(cues = Cues.None, headerSeconds = 545), 545L, 2L shl 20),
            "too long" to Triple(film.file(cues = Cues.None, headerSeconds = 900), 900L, 2L shl 20),
            "cut" to Triple(whole.copyOf(whole.size / 2), 600L, 2L shl 20),
            "no room to look" to Triple(short, 30L, 1L),
            "ends in nothing readable" to Triple(short + ByteArray(3 shl 20), 30L, 2L shl 20),
        )
        for ((name, case) in cases) {
            val (file, seconds, limit) = case
            assertEquals(seconds * 1_000_000, assertNotNull(seeking(file).clusters).reachingTheLastBlock(bytes(file), limit).durationUs, name)
        }
    }

    @Test fun aGapOrRepeatedBytesAreSteppedOver() = runTest {
        val whole = film.file(cues = Cues.None)
        val gap = whole.copyOfRange(0, whole.size / 2) + whole.copyOfRange(whole.size / 2 + 7_001, whole.size)
        val repeated = whole.copyOfRange(0, whole.size / 2) + whole.copyOfRange(whole.size / 2 - 7_001, whole.size)
        for (file in listOf(gap, repeated)) for (second in listOf(100, 330, 500)) assertEquals(film.keyframeAt(second), landing(file, seeking(file), second))
    }

    @Test fun theNextPlaceBehindDamageIsTheNextWholeCluster() = runTest {
        for (cues in listOf(Cues.None, Cues.End)) {
            val file = film.file(cues = cues)
            val found = seeking(file)
            val hole = file.size / 2
            file.fill(0, hole, hole + 70_000)
            val behind = assertNotNull(found.after(bytes(file), hole.toLong()))
            assertTrue(behind.offset >= hole + 70_000, "$cues ${behind.offset}")
            assertEquals(behind.offset, found.after(bytes(file), behind.offset)?.offset, "$cues")
            assertTrue(assertNotNull(found.after(bytes(file), behind.offset + 1)).timeUs > behind.timeUs, "$cues")
            assertNull(found.after(bytes(file), file.size - 100L), "$cues")
        }
    }

    @Test fun clusterBytesInsideTheMediaAreNotAPlace() = runTest {
        val id = hex("1F43B675")
        val block = element("A3", hex("81000080") + ByteArray(20))
        val decoys = mapOf(
            "only the id" to id,
            "no timestamp" to id + hex("90") + ByteArray(16),
            "ends inside the media" to element("1F43B675", element("E7", number(200_000, 4)) + block),
            "only one block" to id + hex("01FFFFFFFFFFFFFF") + element("E7", number(1, 4)) + block,
            "far too late" to id + hex("01FFFFFFFFFFFFFF") + element("E7", number(90_000_000, 4)) + block + block + block + block,
        )
        for ((name, decoy) in decoys) for (sized in listOf(true, false)) {
            val file = film.file(cues = Cues.None, clusterSizes = sized, frame = decoy)
            val found = seeking(file)
            for (second in listOf(0, 61, 299, 432, 599)) assertEquals(film.keyframeAt(second), landing(file, found, second), "$name $second s")
        }
    }

    @Test fun aPlaceFarFromAnyKeyframeStillLandsBeforeIt() = runTest {
        val sparse = Film(seconds = 600, keyframeSeconds = 90)
        val file = sparse.file(cues = Cues.None)
        for (second in listOf(80, 89, 90, 179, 500)) assertEquals(sparse.keyframeAt(second), landing(file, seeking(file), second))
    }

    @Test fun oneClusterForTheWholeFileIsItsOnlyPlace() = runTest {
        val file = film.single(seconds = 30)
        val found = seeking(file)
        assertEquals(29_000_000L, found.clusters?.durationUs)
        for (second in listOf(0, 15, 29)) assertEquals(0, film.secondOf(file, assertNotNull(found.clusters).before(bytes(file), second * 1_000_000L).offset))
    }

    @Test fun aLookupStopsAtItsReadLimitWithTheNearestPlaceSoFar() = runTest {
        val long = Film(seconds = 600, frameBytes = 8_000)
        val file = long.file(cues = Cues.None, clusterSizes = false)
        val found = assertNotNull(seeking(file).clusters)
        for (limit in listOf(0L, 100_000L, 400_000L)) {
            var read = 0L
            val counted = ByteRanges { offset, count -> bytes(file).read(offset, count).also { read += it.size } }
            val place = found.before(counted, 500_000_000L, readLimit = limit)
            assertTrue(read <= limit + 64 * 1024, "read $read of at most $limit")
            assertTrue(long.secondOf(file, place.offset) <= 500)
        }
    }

    @Test fun aLengthThatCannotBeFoundInTimeStaysUnknown() = runTest {
        val file = Film(seconds = 600, frameBytes = 8_000).file(cues = Cues.None, duration = false)
        val found = assertNotNull(matroskaSeeking(bytes(file), file.size.toLong(), readLimit = 1)).clusters
        assertNull(found?.durationUs)
    }

    @Test fun aLookupEndsWithItsCaller() = runTest {
        val file = film.file(cues = Cues.None)
        val found = assertNotNull(seeking(file).clusters)
        val reading = CompletableDeferred<Unit>()
        val lookup = launch { found.before({ _, _ -> reading.complete(Unit); awaitCancellation() }, 300_000_000L) }
        reading.await()
        lookup.cancelAndJoin()
        assertTrue(lookup.isCancelled)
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

    private class Film(private val seconds: Int, private val frameBytes: Int = 400, private val keyframeSeconds: Int = 5) {
        fun keyframeAt(second: Int) = second - second % keyframeSeconds

        fun secondOf(file: ByteArray, offset: Long): Int {
            val at = offset.toInt()
            assertEquals(0x1F43B675L, file.unsigned(at, 4))
            return file.unsigned(at + 4 + 8 + 6, 4).toInt() / 1_000
        }

        fun file(cues: Cues, duration: Boolean = true, clusterSizes: Boolean = true, groups: Boolean = false, keyframes: Boolean = true, frame: ByteArray = ByteArray(0),
            headerSeconds: Int = seconds): ByteArray {
            val info = element("1549A966", element("2AD7B1", number(1_000_000, 4)) +
                (if (duration) element("4489", number((headerSeconds * 1_000f).toRawBits(), 4)) else ByteArray(0)))
            val tracks = MatroskaFile.tracks(track(1, 1) + track(2, 2))
            val clusters = (0 until seconds).map { cluster(it, clusterSizes, groups, keyframes, frame) }
            val starts = clusters.runningFold(0) { at, cluster -> at + cluster.size }
            fun table(from: Int, track: Int = 1) = element("1C53BB6B", (0 until seconds step keyframeSeconds).fold(ByteArray(0)) { points, second ->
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

        private fun cluster(second: Int, sized: Boolean, groups: Boolean, keyframes: Boolean, frame: ByteArray): ByteArray {
            val keyframe = keyframes && second % keyframeSeconds == 0
            val content = element("E7", number(second * 1_000, 4)) + block(2, keyframe = true, groups, frame) + block(1, keyframe, groups, frame)
            return hex("1F43B675") + (if (sized) hex("01000000") + number(content.size, 4) else hex("01FFFFFFFFFFFFFF")) + content
        }

        fun single(seconds: Int): ByteArray {
            val blocks = (0 until seconds).fold(ByteArray(0)) { media, second ->
                media + element("A3", byteArrayOf(0x81.toByte()) + number(second * 1_000, 2) + byteArrayOf(if (second % keyframeSeconds == 0) 0x80.toByte() else 0) + ByteArray(frameBytes))
            }
            val cluster = hex("1F43B67501000000") + number(blocks.size + 10, 4) + element("E7", number(0, 4)) + blocks
            return EBML + segment(element("1549A966", element("2AD7B1", number(1_000_000, 4))) + MatroskaFile.tracks(track(1, 1)) + cluster)
        }

        private fun block(track: Int, keyframe: Boolean, grouped: Boolean, content: ByteArray): ByteArray {
            val frame = ByteArray(frameBytes / 2) + content + ByteArray(frameBytes / 2)
            if (!grouped) return element("A3", byteArrayOf((0x80 or track).toByte(), 0, 0, if (keyframe) 0x80.toByte() else 0) + frame)
            return element("A0", element("A1", byteArrayOf((0x80 or track).toByte(), 0, 0, 0) + frame) + (if (keyframe) ByteArray(0) else element("FB", byteArrayOf(-1))))
        }

        private class Buffer(size: Int) {
            val bytes = ByteArray(size)
            private var at = 0
            fun add(part: ByteArray) { part.copyInto(bytes, at); at += part.size }
        }
    }
}
