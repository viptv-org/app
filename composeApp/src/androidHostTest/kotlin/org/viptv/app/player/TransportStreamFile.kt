package org.viptv.app.player

import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

internal object TransportStreamFile {
    fun of(seconds: IntRange, picture: Int? = null, soundUntil: Int = Int.MAX_VALUE, clockAt: (Int) -> Int = { FIRST_SECOND + it }): ByteArray {
        val filler = packet(0x1FFF, 0, start = false, ByteArray(BODY))
        var counter = 0
        val media = seconds.map { second ->
            val ticks = clockAt(second) * 90_000L
            if (second >= soundUntil) return@map (listOf(clockAlone(counter, ticks)) + List(FILLERS) { filler }).joined()
            val sound = sound(ticks)
            val first = packet(SOUND, counter++, start = true, sound.copyOf(BODY - CLOCK), clock = clock(ticks))
            val rest = sound.drop(BODY - CLOCK).chunked(BODY).map { packet(SOUND, counter++, start = false, it.toByteArray()) }
            (listOf(first) + rest + List(FILLERS) { filler }).joined()
        }
        return (tables(picture) + media).joined()
    }

    // Sound without gaps, which says in its first two bytes which second it belongs to. No two frames are the same.
    fun steady(seconds: IntRange, shift: Int = 0, encoding: Int = 0): ByteArray {
        var counter = 0
        val frames = (seconds.first * 1_000 + FRAME_MILLIS - 1) / FRAME_MILLIS until ((seconds.last + 1) * 1_000 + FRAME_MILLIS - 1) / FRAME_MILLIS
        return (tables() + frames.map { frame ->
            val ticks = (FIRST_SECOND + shift) * 90_000L + frame * FRAME_MILLIS * 90L
            val sound = sound(ticks, number(frame * FRAME_MILLIS / 1_000, 2) + number(frame, 3) + number(encoding, 1) + ByteArray(FRAME_BYTES - 6))
            val first = packet(SOUND, counter++, start = true, sound.copyOf(BODY - CLOCK), clock = clock(ticks))
            (listOf(first) + sound.drop(BODY - CLOCK).chunked(BODY).map { packet(SOUND, counter++, start = false, it.toByteArray()) }).joined()
        }).joined()
    }

    fun tables(picture: Int): ByteArray = tables(picture as Int?).joined()

    fun media(id: Int, stream: Int, at: Long, mark: Boolean, body: ByteArray): ByteArray {
        val header = hex("000001") + number(stream, 1) + number(0, 2) + hex("808005") + time(at) + body
        return header.toList().chunked(BODY - CLOCK).mapIndexed { index, part ->
            packet(id, index, start = index == 0, part.toByteArray(), clock = if (index == 0) clock(at, mark) else null)
        }.joined()
    }

    private fun tables(picture: Int? = null) = listOf(packet(0, 0, start = true, section(0x00, number(1, 2) + number(0xE000 or PROGRAM, 2))),
        packet(PROGRAM, 0, start = true, section(0x02, number(0xE000 or SOUND, 2) + number(0xF000, 2) +
            stream(0x0F, SOUND) + (picture?.let { stream(it, PICTURE) } ?: ByteArray(0)))))

    private fun stream(type: Int, id: Int) = number(type, 1) + number(0xE000 or id, 2) + number(0xF000, 2)

    private fun sound(at: Long, content: ByteArray = ByteArray(Mp4File.SAMPLE)): ByteArray {
        val length = 7 + content.size
        val frame = hex("FFF16C") + number(0x40 or (length shr 11), 1) + number(length shr 3, 1) + number((length and 7 shl 5) or 0x1F, 1) + hex("FC") + content
        return hex("000001C0") + number(8 + frame.size, 2) + hex("808005") + time(at) + frame
    }

    private fun time(at: Long): ByteArray =
        number((0x21 or (at shr 29 and 0x0E).toInt()), 1) + number((at shr 14 and 0xFFFE).toInt() or 1, 2) + number((at shl 1 and 0xFFFE).toInt() or 1, 2)

    private fun clock(at: Long, mark: Boolean = true): ByteArray = hex(if (mark) "50" else "10") + number((at shr 1).toInt(), 4) + hex("7E00")

    private fun clockAlone(counter: Int, at: Long): ByteArray =
        hex("47") + number(SOUND, 2) + number(0x20 or (counter and 0xF), 1) + number(BODY - 1, 1) + clock(at, mark = false) + ByteArray(BODY - CLOCK) { -1 }

    private fun packet(id: Int, counter: Int, start: Boolean, content: ByteArray, clock: ByteArray? = null): ByteArray {
        val spare = BODY - content.size - if (clock != null) CLOCK else 0
        val extra = when {
            clock != null -> number(CLOCK - 1 + spare, 1) + clock + ByteArray(spare) { -1 }
            spare == 0 -> ByteArray(0)
            spare == 1 -> number(0, 1)
            else -> number(spare - 1, 1) + number(0, 1) + ByteArray(spare - 2) { -1 }
        }
        return hex("47") + number((if (start) 0x4000 else 0) or id, 2) + number((if (extra.isEmpty()) 0x10 else 0x30) or (counter and 0xF), 1) + extra + content
    }

    private fun section(table: Int, content: ByteArray): ByteArray {
        val body = number(table, 1) + number(0xB000 or content.size + 9, 2) + number(1, 2) + hex("C10000") + content
        val section = byteArrayOf(0) + body + number(checksum(body), 4)
        return section + ByteArray(BODY - section.size) { -1 }
    }

    private fun checksum(bytes: ByteArray): Int = bytes.fold(-1) { sum, byte ->
        (0 until 8).fold(sum xor (byte.toInt() shl 24)) { value, _ -> (value shl 1) xor (if (value < 0) 0x04C11DB7 else 0) }
    }

    private const val PROGRAM = 0x100
    const val SOUND = 0x101
    const val PICTURE = 0x102
    private const val BODY = 184
    private const val CLOCK = 8
    private const val FILLERS = 200
    const val FIRST_SECOND = 10
    private const val FRAME_MILLIS = 128
    private const val FRAME_BYTES = 2_048
}
