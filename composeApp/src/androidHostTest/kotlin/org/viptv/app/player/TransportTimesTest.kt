package org.viptv.app.player

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class TransportTimesTest {
    private fun read(content: ByteArray, piece: Int = content.size) = TransportTimes().apply {
        for (from in content.indices step piece) read(content, from, minOf(piece, content.size - from))
    }
    private fun TransportTimes.seconds() = listOf(first, newest).map { it!! / 90_000.0 }
    private fun ByteArray.asPictures() = copyOf().also { bytes ->
        for (at in 0 until bytes.size - 3) if (bytes[at] == 0.toByte() && bytes[at + 1] == 0.toByte() && bytes[at + 2] == 1.toByte() && bytes[at + 3] == 0xC0.toByte()) {
            bytes[at + 3] = 0xE0.toByte()
        }
    }
    private fun ByteArray.onAnotherTrack() = copyOf().also { bytes -> for (at in bytes.indices step 188) bytes[at + 2] = (bytes[at + 2] + 1).toByte() }

    @Test fun theTimesAreTheSameHoweverTheStreamIsCut() {
        val content = TransportStreamFile.steady(0 until 20)
        for (piece in listOf(content.size, 4_096, 188, 61)) {
            val times = read(content, piece)
            assertEquals(10.0, times.seconds().first())
            assertEquals(29.968, times.seconds().last(), 0.001)
            assertEquals(19_968, times.mediaMillis)
        }
    }

    @Test fun anythingBetweenThePacketsIsPassedOver() {
        val content = TransportStreamFile.of(0 until 20)
        assertEquals(listOf(10.0, 29.0), read(ByteArray(77) { 1 } + content).seconds())
        val none = read(ByteArray(100_000) { (it * 31).toByte() })
        assertNull(none.first)
        assertFalse(none.settled)
    }

    @Test fun theClockRunsOverItsLastValue() {
        val times = read(TransportStreamFile.of(0 until 20, clockAt = { 95_435 + it }))
        assertEquals(19_000, times.mediaMillis)
        assertEquals(19 * 90_000L, ticksFrom(times.first!!, times.newest!!))
        assertTrue(times.newest!! < times.first!!)
    }

    @Test fun aJumpInsideAConnectionIsNoMedia() {
        val times = read(TransportStreamFile.of(0 until 20, clockAt = { if (it < 10) it else it + 11 }))
        assertEquals(18_000, times.mediaMillis)
        assertEquals(30.0, times.newest!! / 90_000.0)
    }

    @Test fun picturesCountBeforeSound() {
        val times = TransportTimes()
        TransportStreamFile.of(0 until 20).let { times.read(it, 0, it.size) }
        assertTrue(times.settled)
        TransportStreamFile.of(5 until 9).asPictures().onAnotherTrack().let { times.read(it, 0, it.size) }
        assertEquals(listOf(5.0 + 10, 8.0 + 10), times.seconds())
    }
}
