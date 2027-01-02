package org.viptv.app.player

import java.util.zip.CRC32

internal class TransportTimes {
    private val packets = TransportPackets()
    private val pictures = Track(pictures = true)
    private val sound = Track(pictures = false)
    val track get() = if (pictures.first != null) pictures else sound
    val first get() = track.first
    val newest get() = track.newest
    val mediaMillis get() = track.media / TICKS_PER_MILLI
    val settled get() = pictures.first != null || sound.media >= SOUND_ALONE_TICKS

    fun read(bytes: ByteArray, offset: Int, length: Int) = packets.read(bytes, offset, length, ::seen)

    fun seen(packet: TransportPacket) {
        val ticks = packet.ticks
        when (packet.stream.takeIf { ticks != null }) {
            in 0xE0..0xEF -> pictures
            in 0xC0..0xDF -> sound
            else -> null
        }?.begins(packet.id, checkNotNull(ticks))
        pictures.brings(packet); sound.brings(packet)
    }

    class Track(val pictures: Boolean) {
        var id: Int? = null
            private set
        var first: Long? = null
            private set
        @Volatile var newest: Long? = null
            private set
        var media = 0L
            private set
        private val print = CRC32()
        private var begun: Long? = null
        private val times = LongArray(KEPT_UNITS)
        private val prints = LongArray(KEPT_UNITS)
        var units = 0
            private set
        val lastUnit get() = (units - 1).mod(KEPT_UNITS).let { LiveUnit(times[it], prints[it]) }

        fun begins(id: Int, ticks: Long) {
            if (this.id == null) this.id = id else if (this.id != id) return
            begun?.let { keep(it, print.value) }
            begun = ticks
            print.reset()
            val before = newest
            if (before == null) { first = ticks; newest = ticks; return }
            val step = ticksFrom(before, ticks)
            if (step in -REORDERED_TICKS..0) return
            newest = ticks
            if (step in 1..STEADY_TICKS) media += step
        }

        fun brings(packet: TransportPacket) {
            if (packet.id == id && packet.hasBody) print.update(packet.bytes, packet.media, packet.end - packet.media)
        }

        @Synchronized private fun keep(ticks: Long, print: Long) {
            val at = units.mod(KEPT_UNITS)
            times[at] = ticks; prints[at] = print
            units++
        }

        @Synchronized fun kept(): List<LiveUnit> = List(minOf(units, KEPT_UNITS)) { LiveUnit(times[it], prints[it]) }
    }
}

private const val KEPT_UNITS = 3_000
private const val REORDERED_TICKS = 1_000 * TICKS_PER_MILLI
private const val STEADY_TICKS = 1_000 * TICKS_PER_MILLI
private const val SOUND_ALONE_TICKS = 1_000 * TICKS_PER_MILLI
