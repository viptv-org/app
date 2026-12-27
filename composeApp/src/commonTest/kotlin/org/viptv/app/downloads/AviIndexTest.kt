package org.viptv.app.downloads

import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class AviIndexTest {
    @Test fun everyPartIsIndexed() = runTest {
        for (byBytes in listOf(false, true)) {
            val film = AviFile(60, 45, 30, picture = true, soundByBytes = byBytes)
            val index = assertNotNull(index(film.bytes))
            assertEquals(135_000_000, index.durationUs)
            for (stream in index.streams) {
                val samples = film.samples.filter { it.stream == stream.id }
                samples.forEachIndexed { chunk, sample ->
                    assertEquals(chunk, stream.chunkFrom(sample.offset.toLong()))
                    assertEquals((sample.second * 1_000_000).roundToLong(), stream.timeUs(chunk, stream.bytesBefore(chunk)))
                    assertEquals(sample.keyframe, stream.keyframe(chunk), "$chunk")
                }
            }
        }
    }

    @Test fun aPlaceIsTheKeyframeBeforeItWithItsSound() = runTest {
        val film = AviFile(60, 60, picture = true)
        val index = assertNotNull(index(film.bytes))
        for ((asked, keyframe) in listOf(0.0 to 0.0, 4.9 to 0.0, 59.9 to 55.0, 60.0 to 60.0, 118.0 to 115.0, 500.0 to 115.0)) {
            val place = index.before((asked * 1_000_000).toLong())
            assertEquals((keyframe * 1_000_000).toLong(), place.timeUs, "$asked")
            assertEquals(film.samples.first { it.stream == 0 && it.second == keyframe }.offset.toLong(), place.offset, "$asked")
        }
        assertEquals(60_000_000, index.after(55_000_000)?.timeUs)
        assertNull(index.after(115_000_000))
    }

    @Test fun aPartWithoutAnIndexIsReachedByReadingOn() = runTest {
        for (film in listOf(AviFile(60, 300, picture = true, indexedParts = 1).bytes, AviFile(60, 300, picture = true, listsParts = false).bytes,
            AviFile(60, 300, picture = true).cutAt(200))) {
            val index = assertNotNull(index(film))
            assertEquals(360_000_000, index.durationUs)
            assertEquals(55_000_000, index.before(100_000_000).timeUs)
            assertTrue(index.reaches(59_000_000) && index.reaches(100_000_000))
            assertFalse(index.reaches(300_000_000))
        }
    }

    @Test fun anIndexBehindTheReadLimitCountsAsMissing() = runTest {
        val film = AviFile(60, 300, picture = true).bytes
        val index = assertNotNull(index(film) { if (it > film.size / 2) throw ReadLimit() })
        assertEquals(360_000_000, index.durationUs)
        assertEquals(55_000_000, index.before(100_000_000).timeUs)
    }

    @Test fun aLongFileWithoutAnyIndexIsStillReadOn() = runTest {
        val index = assertNotNull(index(AviFile(60, 300, picture = true, listsParts = false, hasOldIndex = false).bytes))
        assertEquals(0, index.before(50_000_000).offset)
        assertFalse(index.reaches(300_000_000))
    }

    @Test fun partsFarBehindFourGigabytesKeepTheirPlace() = runTest {
        val film = AviFile(60, 60).bytes
        val gap = 6L shl 30
        val second = film.indexOfPart(1)
        val moved = film.copyOf()
        moved.moveIndex(gap)
        val index = assertNotNull(aviIndex({ offset, count ->
            ByteArray(minOf(count.toLong(), film.size + gap - offset).coerceAtLeast(0).toInt()) { at ->
                val from = offset + at
                if (from < second) moved[from.toInt()] else if (from < second + gap) 0 else moved[(from - gap).toInt()]
            }
        }, film.size + gap, setOf(0)))
        assertEquals(120_000_000, index.durationUs)
        assertTrue(index.before(90_000_000).offset > gap)
    }

    @Test fun anOrdinaryFileIsLeftAlone() = runTest {
        assertNull(index(AviFile(60).bytes))
        assertNull(index(AviFile(60).bytes + ByteArray(5_000)))
        assertNull(index(AviFile(60, 60).cutAt(30)))
        assertNull(index(MatroskaFile.of()))
    }

    private suspend fun index(film: ByteArray, read: (Long) -> Unit = {}): AviIndex? =
        aviIndex({ offset, count -> read(offset); film.copyOfRange(minOf(offset, film.size.toLong()).toInt(), minOf(offset + count, film.size.toLong()).toInt()) }, film.size.toLong(), setOf(0, 1))

    private fun ByteArray.indexOfPart(part: Int) = indices.filter { decodeToString(it, minOf(it + 4, size)) == "RIFF" }[part]

    private fun ByteArray.moveIndex(gap: Long) {
        val listed = indices.first { decodeToString(it, minOf(it + 4, size)) == "indx" } + 8 + 24 + 16
        val part = indices.filter { decodeToString(it, minOf(it + 4, size)) == "ix00" }[1] + 8 + 12
        for (at in listOf(listed, part)) {
            val old = aviSize(at)
            repeat(8) { this[at + it] = ((old + gap) ushr (8 * it)).toByte() }
        }
    }
}
