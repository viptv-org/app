package org.viptv.app.downloads

internal sealed interface FileEnd {
    data class Declared(val end: Long) : FileEnd
    data object MissingIndex : FileEnd
    data object Unknown : FileEnd
}

internal suspend fun declaredFileEnd(ranges: ByteRanges): FileEnd {
    val head = ranges.read(0, 8)
    return when {
        head.startsWith(EBML_ID) -> EndMatroska(ranges)
        head.looksMp4() -> EndMp4(ranges)
        else -> FileEnd.Unknown
    }
}

internal fun notAFilm(read: (Long, Int) -> ByteArray): String? {
    val head = read(0, 512).decodeToString().trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    fun begins(vararg marks: String) = marks.any { head.startsWith(it, ignoreCase = true) }
    return when {
        begins("#EXTM3U", "<MPD") || begins("<?xml") && "<MPD" in head -> DOWNLOAD_ONLY_STREAMS
        begins("<!doctype html", "<html") -> SOURCE_STOPPED
        else -> null
    }
}

private val EBML_ID = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
private val SEGMENT_ID = byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67)
private val MP4_BOXES = setOf("ftyp", "styp", "moov", "mdat", "free", "skip", "wide", "moof", "sidx", "pdin", "meta", "uuid")
private const val MAX_BOXES = 256

private fun ByteArray.looksMp4(): Boolean {
    if (size < 8) return false
    val type = buildString { for (i in 4 until 8) append((this@looksMp4[i].toInt() and 0xFF).toChar()) }
    return type in MP4_BOXES
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

private fun ByteArray.longAt(offset: Int, length: Int): Long {
    var value = 0L
    for (i in 0 until length) value = (value shl 8) or (this[offset + i].toLong() and 0xFF)
    return value
}

private data class Vint(val length: Int, val value: Long, val unknown: Boolean)

private fun vint(bytes: ByteArray, offset: Int): Vint? {
    if (offset >= bytes.size) return null
    val first = bytes[offset].toInt() and 0xFF
    if (first == 0) return null
    var length = 1
    var mask = 0x80
    while (first and mask == 0) { length++; mask = mask shr 1 }
    if (offset + length > bytes.size) return null
    var value = (first and (mask - 1)).toLong()
    var allOnes = value == (mask - 1).toLong()
    for (i in 1 until length) {
        val byte = bytes[offset + i].toInt() and 0xFF
        value = (value shl 8) or byte.toLong()
        allOnes = allOnes && byte == 0xFF
    }
    return Vint(length, value, allOnes)
}

private suspend fun EndMatroska(ranges: ByteRanges): FileEnd {
    val head = ranges.read(0, 64)
    val headerSize = vint(head, 4) ?: return FileEnd.Unknown
    if (headerSize.unknown) return FileEnd.Unknown
    val segmentOffset = 4L + headerSize.length + headerSize.value
    val segment = ranges.read(segmentOffset, 16)
    if (!segment.startsWith(SEGMENT_ID)) return FileEnd.Unknown
    val size = vint(segment, 4) ?: return FileEnd.Unknown
    if (size.unknown) return FileEnd.Unknown
    return FileEnd.Declared(segmentOffset + 4 + size.length + size.value)
}

private suspend fun EndMp4(ranges: ByteRanges): FileEnd {
    var offset = 0L
    var moov = false
    repeat(MAX_BOXES) {
        val head = ranges.read(offset, 16)
        if (head.size < 8) return if (moov) FileEnd.Declared(offset) else FileEnd.MissingIndex
        var size = head.longAt(0, 4) and 0xFFFFFFFFL
        val header = if (size == 1L) {
            if (head.size < 16) return if (moov) FileEnd.Declared(offset) else FileEnd.MissingIndex
            size = head.longAt(8, 8)
            16
        } else 8
        if (size == 0L) return if (moov) FileEnd.Unknown else FileEnd.MissingIndex
        if (size < header) return FileEnd.Unknown
        if (head[4] == 'm'.code.toByte() && head[5] == 'o'.code.toByte() && head[6] == 'o'.code.toByte() && head[7] == 'v'.code.toByte()) moov = true
        val next = offset + size
        if (next <= offset) return FileEnd.Unknown
        offset = next
    }
    return FileEnd.Unknown
}
