package org.viptv.app.downloads

internal class AviFile(private vararg val parts: Int, private val picture: Boolean = false, private val indexedParts: Int = parts.size,
    private val listsParts: Boolean = true, private val hasOldIndex: Boolean = true, private val soundByBytes: Boolean = false) {
    class Sample(val stream: Int, val second: Double, val offset: Int, val keyframe: Boolean)

    private val sound = if (picture) 1 else 0
    private val streams = if (picture) 2 else 1
    private var indexes = Array(parts.size) { IntArray(streams) }
    val samples = mutableListOf<Sample>()
    val bytes: ByteArray

    init { write(); bytes = write() }

    fun cutAt(second: Int): ByteArray = bytes.copyOf(samples.first { it.stream == sound && it.second == second.toDouble() }.offset + 8 + 100)

    private fun write(): ByteArray {
        samples.clear()
        val file = Bytes()
        val places = Array(parts.size) { IntArray(streams) }
        var second = 0
        parts.forEachIndexed { part, seconds ->
            val start = file.size
            file += "RIFF".encodeToByteArray() + ByteArray(4) + (if (part == 0) "AVI " else "AVIX").encodeToByteArray()
            if (part == 0) file += header()
            val media = file.size
            file += "LIST".encodeToByteArray() + ByteArray(4) + "movi".encodeToByteArray()
            val from = samples.size
            repeat(seconds) {
                if (picture) repeat(FRAMES) { frame ->
                    samples += Sample(0, second + frame.toDouble() / FRAMES, file.size, keyframe = second % KEYFRAME_SECONDS == 0 && frame == 0)
                    file += chunk("00dc", ByteArray(PICTURE_BYTES + frame))
                }
                samples += Sample(sound, second.toDouble(), file.size, keyframe = true)
                file += chunk("0${sound}wb", byteArrayOf((second shr 8).toByte(), second.toByte()) + ByteArray(SOUND_BYTES - 2))
                second++
            }
            val held = samples.drop(from)
            if (listsParts && part < indexedParts) repeat(streams) { stream ->
                places[part][stream] = file.size
                file += partIndex(stream, held.filter { it.stream == stream }, media)
            }
            file.put(media + 4, little(file.size - media - 8, 4))
            if (part == 0 && hasOldIndex) file += oldIndex(held, media + 8)
            file.put(start + 4, little(file.size - start - 8, 4))
        }
        indexes = places
        return file.joined()
    }

    private fun header(): ByteArray {
        val main = chunk("avih", little(1_000_000 / FRAMES, 4) + ByteArray(8) + little(if (hasOldIndex) 0x10 else 0, 4) + little(parts[0] * FRAMES, 4) +
            ByteArray(4) + little(streams, 4) + ByteArray(28))
        val picture = if (!picture) ByteArray(0) else stream(0, "vids", scale = 1, rate = FRAMES, length = parts.sum() * FRAMES, sampleBytes = 0,
            little(40, 4) + little(64, 4) + little(64, 4) + little(1, 2) + little(24, 2) + "XVID".encodeToByteArray() + ByteArray(20))
        val sound = stream(sound, "auds", scale = 1, rate = if (soundByBytes) SOUND_BYTES else 1, length = parts.sum() * (if (soundByBytes) SOUND_BYTES else 1),
            sampleBytes = if (soundByBytes) 1 else 0, little(0xFF, 2) + little(1, 2) + little(8_000, 4) + little(SOUND_BYTES, 4) + little(1, 2) + little(16, 2) +
                little(2, 2) + MatroskaFile.hex("1588"))
        return list("hdrl", main + picture + sound)
    }

    private fun stream(id: Int, type: String, scale: Int, rate: Int, length: Int, sampleBytes: Int, format: ByteArray): ByteArray {
        val header = chunk("strh", type.encodeToByteArray() + ByteArray(16) + little(scale, 4) + little(rate, 4) + ByteArray(4) + little(length, 4) +
            ByteArray(8) + little(sampleBytes, 4) + ByteArray(8))
        val index = if (!listsParts) ByteArray(0) else chunk("indx", little(4, 2) + ByteArray(2) + little(indexedParts, 4) + "0$id${if (type == "vids") "dc" else "wb"}".encodeToByteArray() +
            ByteArray(12) + indexes.fold(ByteArray(0)) { all, part -> all + little(part[id], 4) + ByteArray(12) })
        return list("strl", header + chunk("strf", format) + index)
    }

    private fun partIndex(stream: Int, held: List<Sample>, base: Int) = chunk("ix0$stream", little(2, 2) + byteArrayOf(0, 1) + little(held.size, 4) + ByteArray(4) +
        little(base, 4) + ByteArray(8) + held.fold(Bytes()) { all, sample ->
            all.apply { this += little(sample.offset + 8 - base, 4) + little(size(sample) or (if (sample.keyframe) 0 else Int.MIN_VALUE), 4) }
        }.joined())

    private fun oldIndex(held: List<Sample>, base: Int) = chunk("idx1", held.fold(Bytes()) { all, sample ->
        all.apply { this += "0${sample.stream}${if (picture && sample.stream == 0) "dc" else "wb"}".encodeToByteArray() + little(if (sample.keyframe) 0x10 else 0, 4) +
            little(sample.offset - base, 4) + little(size(sample), 4) }
    }.joined())

    private fun size(sample: Sample) = if (picture && sample.stream == 0) PICTURE_BYTES + ((sample.second % 1) * FRAMES).toInt() else SOUND_BYTES
    private fun list(type: String, content: ByteArray) = chunk("LIST", type.encodeToByteArray() + content)
    private fun chunk(id: String, content: ByteArray) = id.encodeToByteArray() + little(content.size, 4) + content + ByteArray(content.size and 1)
    private fun little(value: Int, length: Int) = ByteArray(length) { (value ushr (8 * it)).toByte() }

    private class Bytes {
        private var content = ByteArray(1 shl 16)
        var size = 0
            private set
        operator fun plusAssign(more: ByteArray) {
            while (size + more.size > content.size) content = content.copyOf(content.size * 2)
            more.copyInto(content, size)
            size += more.size
        }
        fun put(at: Int, value: ByteArray) { value.copyInto(content, at) }
        fun joined() = content.copyOf(size)
    }

    companion object {
        const val FRAMES = 4
        const val KEYFRAME_SECONDS = 5
        private const val PICTURE_BYTES = 200
        private const val SOUND_BYTES = 400
    }
}
