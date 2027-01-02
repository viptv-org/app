package org.viptv.app.player

internal class TransportTimes {
    private val packet = ByteArray(PACKET_BYTES)
    private var held = 0
    private val pictures = Track()
    private val sound = Track()
    private val track get() = if (pictures.first != null) pictures else sound
    val first get() = track.first
    val newest get() = track.newest
    val mediaMillis get() = track.media / TICKS_PER_MILLI
    val settled get() = pictures.first != null || sound.media >= SOUND_ALONE_TICKS

    fun read(bytes: ByteArray, offset: Int, length: Int) {
        var at = offset
        val end = offset + length
        while (at < end) {
            if (held == 0 && bytes[at] != SYNC) { at++; continue }
            if (held == 0 && end - at >= PACKET_BYTES) { readPacket(bytes, at); at += PACKET_BYTES; continue }
            val used = minOf(PACKET_BYTES - held, end - at)
            bytes.copyInto(packet, held, at, at + used)
            held += used; at += used
            if (held == PACKET_BYTES) { readPacket(packet, 0); held = 0 }
        }
    }

    private fun readPacket(bytes: ByteArray, at: Int) {
        fun byte(index: Int) = bytes[index].toInt() and 0xFF
        val starts = byte(at + 1) and 0x40 != 0
        val content = byte(at + 3) shr 4 and 3
        if (!starts || content and 1 == 0) return
        val body = at + 4 + if (content == 3) 1 + byte(at + 4) else 0
        if (body + TIMED_HEADER_BYTES > at + PACKET_BYTES) return
        if (byte(body) != 0 || byte(body + 1) != 0 || byte(body + 2) != 1 || byte(body + 7) and 0x80 == 0) return
        val track = when (byte(body + 3)) { in 0xE0..0xEF -> pictures; in 0xC0..0xDF -> sound; else -> return }
        val id = byte(at + 1) and 0x1F shl 8 or byte(at + 2)
        track.seen(id, (byte(body + 9) shr 1 and 7).toLong() shl 30 or (byte(body + 10).toLong() shl 22) or
            ((byte(body + 11) shr 1).toLong() shl 15) or (byte(body + 12).toLong() shl 7) or (byte(body + 13) shr 1).toLong())
    }

    private class Track {
        private var id: Int? = null
        var first: Long? = null
            private set
        @Volatile var newest: Long? = null
            private set
        var media = 0L
            private set

        fun seen(id: Int, ticks: Long) {
            if (this.id == null) this.id = id else if (this.id != id) return
            val before = newest
            if (before == null) { first = ticks; newest = ticks; return }
            val step = ticksFrom(before, ticks)
            if (step in -REORDERED_TICKS..0) return
            newest = ticks
            if (step in 1..STEADY_TICKS) media += step
        }
    }
}

private const val PACKET_BYTES = 188
private const val TIMED_HEADER_BYTES = 14
private const val SYNC: Byte = 0x47
private const val REORDERED_TICKS = 1_000 * TICKS_PER_MILLI
private const val STEADY_TICKS = 1_000 * TICKS_PER_MILLI
private const val SOUND_ALONE_TICKS = 1_000 * TICKS_PER_MILLI
