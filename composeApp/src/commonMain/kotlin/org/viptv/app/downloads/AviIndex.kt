package org.viptv.app.downloads

import kotlin.math.roundToLong

private const val FARTHEST_READ_THROUGH_US = 120_000_000L
private const val MAX_HEADER_BYTES = 4L shl 20
private const val MAX_INDEX_BYTES = 64L shl 20
private const val CHUNKS_BEHIND_THE_LAST = 64
private const val LEGACY_KEYFRAME = 0x10L
private const val NOT_A_KEYFRAME = 0x80000000L

internal class AviIndex(val streams: List<AviStream>, whole: Boolean) {
    private val leading = streams.firstOrNull { it.picture } ?: streams.first()
    private val indexedUntilUs = streams.minOf { it.endUs }
    val lastOffset = streams.maxOf { it.lastOffset }
    val durationUs = streams.maxOf { if (whole) it.endUs else maxOf(it.endUs, it.listedUs) }

    fun before(timeUs: Long): SeekPlace {
        val places = streams.map { it.before(timeUs) }
        return SeekPlace(places.minOf { it.timeUs }, places.minOf { it.offset })
    }

    fun after(timeUs: Long): SeekPlace? = leading.after(timeUs)

    fun reaches(timeUs: Long) = timeUs <= indexedUntilUs || timeUs - before(timeUs).timeUs <= FARTHEST_READ_THROUGH_US
}

internal class AviStream(val id: Int, val picture: Boolean, private val clock: AviClock, private val chunks: AviChunks) {
    private val keyframes = if (picture) chunks.keyframes.takeIf { it.size > 0 } ?: Numbers().apply { add(0) } else null
    private val entries = if (chunks.offsets.size == 0) 0 else keyframes?.size ?: chunks.offsets.size
    val listedUs = clock.listedUs
    val endUs = timeUs(chunks.offsets.size, bytesBefore(chunks.offsets.size))
    val lastOffset = if (chunks.offsets.size == 0) 0 else chunks.offsets[chunks.offsets.size - 1]

    fun timeUs(chunk: Int, bytesBefore: Long) = clock.timeUs(chunk, bytesBefore)
    fun bytesBefore(chunk: Int) = if (chunk < chunks.offsets.size) chunks.bytesBefore[chunk] else chunks.bytes
    fun chunkFrom(offset: Long) = firstOf(chunks.offsets.size) { chunks.offsets[it] >= offset }
    fun keyframe(chunk: Int): Boolean {
        val listed = keyframes ?: return true
        val at = firstOf(listed.size) { listed[it] >= chunk }
        return chunk == 0 || at < listed.size && listed[at] == chunk.toLong()
    }
    fun before(timeUs: Long) = if (entries == 0) SeekPlace(0, 0) else place((following(timeUs) - 1).coerceAtLeast(0))
    fun after(timeUs: Long) = following(timeUs).takeIf { it < entries }?.let(::place)

    private fun following(timeUs: Long) = firstOf(entries) { place(it).timeUs > timeUs }
    private fun place(entry: Int): SeekPlace {
        val chunk = keyframes?.get(entry)?.toInt() ?: entry
        return SeekPlace(timeUs(chunk, bytesBefore(chunk)), chunks.offsets[chunk])
    }
}

internal class AviClock(private val scale: Long, private val rate: Long, private val sampleBytes: Long, private val listedSamples: Long) {
    val listedUs get() = micros(listedSamples)
    fun timeUs(chunk: Int, bytesBefore: Long) = micros(if (sampleBytes == 0L) chunk.toLong() else bytesBefore / sampleBytes)
    private fun micros(samples: Long) = (samples.toDouble() * scale * 1_000_000 / rate).roundToLong()
}

internal class AviChunks {
    val offsets = Numbers()
    val bytesBefore = Numbers()
    val keyframes = Numbers()
    var bytes = 0L
        private set

    fun add(offset: Long, size: Long, keyframe: Boolean) {
        if (keyframe) keyframes.add(offsets.size.toLong())
        offsets.add(offset)
        bytesBefore.add(bytes)
        bytes += size
    }
}

internal class Numbers {
    private var values = LongArray(16)
    var size = 0
        private set

    operator fun get(at: Int) = values[at]
    fun add(value: Long) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }
}

private inline fun firstOf(count: Int, holds: (Int) -> Boolean): Int {
    var from = 0
    var until = count
    while (from < until) {
        val middle = (from + until) / 2
        if (holds(middle)) until = middle else from = middle + 1
    }
    return from
}

private class AviHeader(val id: Int, val picture: Boolean, val clock: AviClock, val indexes: List<Long>?)

internal fun ByteArray.aviId(at: Int) = decodeToString(at, at + 4)
internal fun ByteArray.aviSize(at: Int) = little(at, 4)
internal fun aviStreamOf(chunk: String): Int? =
    if (chunk.length == 4 && chunk.substring(2) in setOf("dc", "db", "wb")) chunk.take(2).toIntOrNull() else null

private fun ByteArray.little(at: Int, length: Int): Long =
    (0 until length).fold(0L) { value, byte -> value or ((this[at + byte].toLong() and 0xFF) shl (8 * byte)) }
private fun padded(size: Long) = size + (size and 1)

// Only the first part of a long file has the old index; the header lists one index for every part.
internal suspend fun aviIndex(ranges: ByteRanges, length: Long, tracks: Set<Int>): AviIndex? = try {
    AviParts(ranges, length).index(tracks)
} catch (_: Unreadable) { null } catch (_: ReadLimit) { null }

private class AviParts(private val ranges: ByteRanges, private val length: Long) {
    private val window = ByteWindow(ranges)

    suspend fun index(tracks: Set<Int>): AviIndex? {
        val head = window.at(0, 24)
        if (head.aviId(0) != "RIFF" || head.aviId(8) != "AVI " || head.aviId(12) != "LIST" || head.aviId(20) != "hdrl") return null
        val firstEnd = 8 + padded(head.aviSize(4))
        val headerSize = head.aviSize(16)
        if (firstEnd + 12 > length || headerSize !in 4..MAX_HEADER_BYTES) return null
        val headers = headers(window.at(24, headerSize.toInt() - 4)).filter { it.id in tracks }
        if (headers.isEmpty() || !headers.any { it.indexes.orEmpty().any { at -> at >= firstEnd } } && !startsAPart(firstEnd)) return null
        val first = if (headers.all { it.indexes != null }) emptyMap() else legacy(20 + padded(headerSize), firstEnd)
        var whole = true
        val streams = headers.map { header ->
            val chunks = if (header.indexes == null) first[header.id] ?: AviChunks() else AviChunks()
            whole = header.indexes?.all { reads(it, chunks) } == true && whole
            AviStream(header.id, header.picture, header.clock, chunks)
        }
        return AviIndex(streams, whole && !goesOnBehind(streams.maxOf { it.lastOffset }))
    }

    private suspend fun goesOnBehind(chunk: Long): Boolean {
        var at = chunk
        repeat(CHUNKS_BEHIND_THE_LAST) {
            if (at + 12 > length) return false
            if (startsAPart(at)) return true
            at += 8 + padded(window.at(at, 8).aviSize(4))
        }
        return true
    }

    private suspend fun startsAPart(at: Long) = window.at(at, 12).let { it.aviId(0) == "RIFF" && it.aviId(8) == "AVIX" }

    private fun headers(content: ByteArray): List<AviHeader> =
        content.chunks().filter { (id, at) -> id == "LIST" && content.aviId(at) == "strl" }.mapIndexedNotNull { id, (_, at, size) ->
            val stream = content.copyOfRange(at + 4, at + size).let { bytes -> bytes.chunks().associate { (name, from, count) -> name to bytes.copyOfRange(from, from + count) } }
            val header = stream["strh"]?.takeIf { it.size >= 48 } ?: return@mapIndexedNotNull null
            val scale = header.little(20, 4)
            val rate = header.little(24, 4)
            if (scale == 0L || rate == 0L) return@mapIndexedNotNull null
            AviHeader(id, header.aviId(0) == "vids", AviClock(scale, rate, header.little(44, 4), header.little(32, 4)), stream["indx"]?.let(::listed))
        }

    private fun listed(index: ByteArray): List<Long>? {
        if (index.size < 24 || index.little(0, 2) != 4L || index[3].toInt() != 0) return null
        val count = minOf(index.little(4, 4), (index.size - 24) / 16L).toInt()
        return (0 until count).map { index.little(24 + it * 16, 8) }.takeIf { it.isNotEmpty() }
    }

    private suspend fun reads(at: Long, chunks: AviChunks) = try { read(at, chunks) } catch (_: ReadLimit) { false }

    private suspend fun read(at: Long, chunks: AviChunks): Boolean {
        if (at < 0 || at + 32 > length) return false
        val head = window.at(at, 32)
        val entry = head.little(8, 2).toInt() * 4
        val count = head.little(12, 4)
        if (!head.aviId(0).startsWith("ix") && !head.aviId(0).endsWith("ix") || head[11].toInt() != 1 || entry < 8) return false
        if (count * entry > MAX_INDEX_BYTES || at + 32 + count * entry > length) return false
        val base = head.little(20, 8)
        val body = ranges.read(at + 32, (count * entry).toInt())
        if (body.size < count * entry) return false
        for (from in 0 until body.size step entry) {
            val size = body.little(from + 4, 4)
            chunks.add(base + body.little(from, 4) - 8, size and NOT_A_KEYFRAME.inv(), keyframe = size and NOT_A_KEYFRAME == 0L)
        }
        return true
    }

    private suspend fun legacy(from: Long, end: Long): Map<Int, AviChunks> {
        var at = from
        var media = 0L
        while (at + 12 <= end) {
            val head = window.at(at, 12)
            if (head.aviId(0) == "LIST" && head.aviId(8) == "movi") media = at + 8
            if (head.aviId(0) == "idx1" && media > 0) return legacy(ranges.read(at + 8, minOf(head.aviSize(4), MAX_INDEX_BYTES).toInt()), media)
            at += 8 + padded(head.aviSize(4))
        }
        return emptyMap()
    }

    private fun legacy(index: ByteArray, media: Long): Map<Int, AviChunks> = buildMap {
        val base = if (index.size < 16 || index.aviSize(8) >= media) 0 else media
        for (from in 0..index.size - 16 step 16) {
            val stream = aviStreamOf(index.aviId(from)) ?: continue
            getOrPut(stream, ::AviChunks).add(base + index.aviSize(from + 8), index.aviSize(from + 12), keyframe = index.little(from + 4, 4) and LEGACY_KEYFRAME != 0L)
        }
    }
}

private fun ByteArray.chunks(): List<Triple<String, Int, Int>> = buildList {
    var at = 0
    while (at + 8 <= this@chunks.size) {
        val size = minOf(aviSize(at + 4), this@chunks.size - at - 8L).toInt()
        add(Triple(aviId(at), at + 8, size))
        at += 8 + size + (size and 1)
    }
}
