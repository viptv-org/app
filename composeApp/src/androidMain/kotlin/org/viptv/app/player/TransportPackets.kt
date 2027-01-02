package org.viptv.app.player

internal class TransportPackets {
    private val split = ByteArray(PACKET_BYTES)
    private var held = 0
    private val packet = TransportPacket()

    fun read(bytes: ByteArray, offset: Int, length: Int, found: (TransportPacket) -> Unit) {
        var at = offset
        val end = offset + length
        while (at < end) {
            if (held == 0 && bytes[at] != SYNC) { at++; continue }
            if (held == 0 && end - at >= PACKET_BYTES) { found(packet.on(bytes, at)); at += PACKET_BYTES; continue }
            val used = minOf(PACKET_BYTES - held, end - at)
            bytes.copyInto(split, held, at, at + used)
            held += used; at += used
            if (held == PACKET_BYTES) { held = 0; found(packet.on(split, 0)) }
        }
    }

    fun begun(): ByteArray = split.copyOf(held)
    fun forget() { held = 0 }
}

internal fun isTransportStream(bytes: ByteArray, offset: Int, length: Int): Boolean =
    (offset until offset + minOf(length, PACKET_BYTES)).any { first -> (first until offset + length step PACKET_BYTES).all { bytes[it] == SYNC } }

internal class TransportPacket {
    lateinit var bytes: ByteArray
        private set
    private var at = 0
    var body = 0
        private set
    val end get() = at + PACKET_BYTES
    val id get() = byte(at + 1) and 0x1F shl 8 or byte(at + 2)
    val starts get() = byte(at + 1) and 0x40 != 0
    val hasBody get() = body < end
    val marked get() = byte(at + 3) and 0x20 != 0 && byte(at + 4) > 0 && byte(at + 5) and 0x40 != 0
    private val startsMedia get() = starts && body + MEDIA_HEADER_BYTES <= end && byte(body) == 0 && byte(body + 1) == 0 && byte(body + 2) == 1
    val stream get() = if (startsMedia) byte(body + 3) else null
    val media get() = if (startsMedia) minOf(end, body + MEDIA_HEADER_BYTES + byte(body + 8)) else body
    val ticks: Long? get() = if (!startsMedia || body + TIMED_HEADER_BYTES > end || byte(body + 7) and 0x80 == 0) null else
        (byte(body + 9) shr 1 and 7).toLong() shl 30 or (byte(body + 10).toLong() shl 22) or ((byte(body + 11) shr 1).toLong() shl 15) or
            (byte(body + 12).toLong() shl 7) or (byte(body + 13) shr 1).toLong()

    fun on(bytes: ByteArray, at: Int) = apply {
        this.bytes = bytes; this.at = at
        val content = byte(at + 3) shr 4 and 3
        body = if (content and 1 == 0) end else minOf(end, at + 4 + if (content == 3) 1 + byte(at + 4) else 0)
    }

    fun copy(): ByteArray = bytes.copyOfRange(at, end)
    fun byte(index: Int) = bytes[index].toInt() and 0xFF
}

internal const val PACKET_BYTES = 188
private const val SYNC: Byte = 0x47
private const val MEDIA_HEADER_BYTES = 9
private const val TIMED_HEADER_BYTES = 14
