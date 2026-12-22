package org.viptv.app.downloads

internal fun interface ByteRanges {
    suspend fun read(offset: Long, count: Int): ByteArray
}

// Null when the container is not Matroska or MP4, or its track list can't be read in full.
internal suspend fun containerTracks(ranges: ByteRanges): List<DownloadTrack>? {
    val window = ByteWindow(ranges)
    return try {
        val head = window.at(0, 12)
        when {
            head.unsigned(0, 4) == EBML -> matroskaTracks(window)
            head.text(4, 4) in MP4_STARTS -> mp4Tracks(window)
            else -> null
        }
    } catch (_: Unreadable) { null }
}

private class Unreadable : Exception()

private class ByteWindow(private val ranges: ByteRanges) {
    private var start = 0L
    private var bytes = ByteArray(0)

    suspend fun at(offset: Long, count: Int): ByteArray {
        if (offset < start || offset + count > start + bytes.size) {
            bytes = ranges.read(offset, maxOf(count, WINDOW_BYTES))
            start = offset
        }
        val from = (offset - start).toInt()
        if (from + count > bytes.size) throw Unreadable()
        return bytes.copyOfRange(from, from + count)
    }
}

private const val WINDOW_BYTES = 64 * 1024
private const val MAX_TRACK_LIST_BYTES = 4L shl 20
private const val MAX_ELEMENTS = 256

private fun ByteArray.unsigned(from: Int, count: Int): Long =
    (from until from + count).fold(0L) { value, index -> (value shl 8) or (this[index].toLong() and 0xff) }

private fun ByteArray.text(from: Int, count: Int): String = decodeToString(from, from + count).substringBefore('\u0000')

private const val EBML = 0x1A45DFA3L
private const val SEGMENT = 0x18538067L
private const val SEEK_HEAD = 0x114D9B74L
private const val SEEK = 0x4DBBL
private const val SEEK_ID = 0x53ABL
private const val SEEK_POSITION = 0x53ACL
private const val CLUSTER = 0x1F43B675L
private const val TRACKS = 0x1654AE6BL
private const val TRACK_ENTRY = 0xAEL
private const val TRACK_TYPE = 0x83L
private const val TRACK_NAME = 0x536EL
private const val TRACK_LANGUAGE = 0x22B59CL
private const val TRACK_LANGUAGE_TAG = 0x22B59DL
private const val TRACK_FORCED = 0x55AAL

private class Element(val id: Long, val start: Long, val size: Long?) {
    val end: Long get() = start + (size ?: throw Unreadable())
}

private fun element(bytes: ByteArray, from: Int, base: Long): Element {
    val idLength = vintLength(bytes, from, 4)
    val sizeAt = from + idLength
    val sizeLength = vintLength(bytes, sizeAt, 8)
    if (sizeAt + sizeLength > bytes.size) throw Unreadable()
    val mask = (1L shl (7 * sizeLength)) - 1
    val size = bytes.unsigned(sizeAt, sizeLength) and mask
    return Element(bytes.unsigned(from, idLength), base + sizeAt + sizeLength, size.takeIf { it != mask })
}

private fun vintLength(bytes: ByteArray, at: Int, limit: Int): Int {
    if (at >= bytes.size) throw Unreadable()
    val length = (bytes[at].toInt() and 0xff).countLeadingZeroBits() - 23
    if (length > limit || at + length > bytes.size) throw Unreadable()
    return length
}

private const val ELEMENT_HEADER_BYTES = 12

private suspend fun ByteWindow.element(offset: Long): Element = element(at(offset, ELEMENT_HEADER_BYTES), 0, offset)

private suspend fun ByteWindow.children(parent: Element): List<Pair<Long, ByteArray>> {
    val size = parent.size?.takeIf { it <= MAX_TRACK_LIST_BYTES } ?: throw Unreadable()
    return children(at(parent.start, size.toInt()))
}

private fun children(bytes: ByteArray): List<Pair<Long, ByteArray>> = buildList {
    var at = 0
    while (at < bytes.size) {
        val child = element(bytes, at, 0)
        if (child.end > bytes.size) throw Unreadable()
        add(child.id to bytes.copyOfRange(child.start.toInt(), child.end.toInt()))
        at = child.end.toInt()
    }
}

private suspend fun matroskaTracks(window: ByteWindow): List<DownloadTrack>? {
    var segment = window.element(window.element(0).end)
    repeat(MAX_ELEMENTS) { if (segment.id != SEGMENT) segment = window.element(segment.end) }
    if (segment.id != SEGMENT) return null
    var listed: Long? = null
    var at = segment.start
    repeat(MAX_ELEMENTS) {
        val element = window.element(at)
        when (element.id) {
            TRACKS -> return window.children(element).filter { it.first == TRACK_ENTRY }.mapNotNull { matroskaTrack(children(it.second)) }
            SEEK_HEAD -> listed = listed ?: trackListPosition(window.children(element))?.let { segment.start + it }
            CLUSTER -> return listed?.let { window.element(it) }?.takeIf { it.id == TRACKS }?.let { tracks ->
                window.children(tracks).filter { it.first == TRACK_ENTRY }.mapNotNull { matroskaTrack(children(it.second)) }
            }
        }
        at = element.end
    }
    return null
}

private fun trackListPosition(seekHead: List<Pair<Long, ByteArray>>): Long? =
    seekHead.filter { it.first == SEEK }.map { children(it.second).toMap() }
        .firstOrNull { entry -> entry[SEEK_ID]?.let { it.size == 4 && it.unsigned(0, 4) == TRACKS } == true }
        ?.get(SEEK_POSITION)?.let { it.unsigned(0, it.size) }

private fun matroskaTrack(entry: List<Pair<Long, ByteArray>>): DownloadTrack? {
    val fields = entry.toMap()
    val kind = when (fields[TRACK_TYPE]?.let { it.unsigned(0, it.size) }) { 2L -> "audio"; 0x11L -> "subtitle"; else -> return null }
    val language = (fields[TRACK_LANGUAGE_TAG] ?: fields[TRACK_LANGUAGE])?.let { it.text(0, it.size) }
    return DownloadTrack(kind, downloadTrackLanguage(language), fields[TRACK_NAME]?.label(), embedded = true,
        forced = fields[TRACK_FORCED]?.let { it.unsigned(0, it.size) } == 1L)
}

private fun ByteArray.label(): String? = text(0, size).trim().takeIf { it.isNotEmpty() }

private val MP4_STARTS = setOf("ftyp", "moov", "wide", "free", "skip", "mdat")
private val MP4_SUBTITLES = setOf("sbtl", "subt", "clcp", "text")
private const val MAX_BOX_BYTES = 4096L

private class Mp4Box(val type: String, val start: Long, val end: Long)

private suspend fun ByteWindow.box(offset: Long): Mp4Box {
    val head = at(offset, 8)
    val type = head.text(4, 4)
    return when (val size = head.unsigned(0, 4)) {
        0L -> Mp4Box(type, offset + 8, Long.MAX_VALUE)
        1L -> Mp4Box(type, offset + 16, offset + at(offset + 8, 8).unsigned(0, 8))
        else -> Mp4Box(type, offset + 8, offset + size)
    }.also { if (it.end < it.start) throw Unreadable() }
}

private suspend fun ByteWindow.boxes(parent: Mp4Box): List<Mp4Box> = buildList {
    var at = parent.start
    while (at + 8 <= parent.end) {
        if (size >= MAX_ELEMENTS) throw Unreadable()
        add(box(at).also { at = it.end })
    }
}

private suspend fun ByteWindow.payload(box: Mp4Box, least: Int): ByteArray =
    at(box.start, minOf(box.end - box.start, MAX_BOX_BYTES).toInt()).also { if (it.size < least) throw Unreadable() }

private class Mp4Track(val id: Long, val track: DownloadTrack, val handler: String)

private suspend fun mp4Tracks(window: ByteWindow): List<DownloadTrack>? {
    var at = 0L
    repeat(MAX_ELEMENTS) {
        val box = window.box(at)
        if (box.type != "moov") { at = box.end; return@repeat }
        val chapters = mutableSetOf<Long>()
        val tracks = window.boxes(box).filter { it.type == "trak" }.mapNotNull { window.mp4Track(it, chapters) }
        return tracks.filterNot { it.handler == "text" && it.id in chapters }.map { it.track }
    }
    return null
}

private suspend fun ByteWindow.mp4Track(trak: Mp4Box, chapters: MutableSet<Long>): Mp4Track? {
    val parts = boxes(trak).associateBy { it.type }
    parts["tref"]?.let { boxes(it) }?.filter { it.type == "chap" }?.forEach { box ->
        val ids = payload(box, 0)
        for (index in 0 until ids.size / 4) chapters += ids.unsigned(index * 4, 4)
    }
    val header = payload(parts["tkhd"] ?: throw Unreadable(), 24)
    val media = boxes(parts["mdia"] ?: throw Unreadable()).associateBy { it.type }
    val handler = payload(media["hdlr"] ?: throw Unreadable(), 12).text(8, 4)
    val kind = when (handler) { "soun" -> "audio"; in MP4_SUBTITLES -> "subtitle"; else -> return null }
    val language = media["elng"]?.let { payload(it, 4) }?.let { it.text(4, it.size - 4) }
        ?: packedLanguage(payload(media["mdhd"] ?: throw Unreadable(), 22))
    val label = parts["udta"]?.let { boxes(it) }?.firstOrNull { it.type == "name" }?.let { payload(it, 0).label() }
    val id = if (header[0].toInt() == 1) header.unsigned(20, 4) else header.unsigned(12, 4)
    return Mp4Track(id, DownloadTrack(kind, downloadTrackLanguage(language), label, embedded = true), handler)
}

private fun packedLanguage(header: ByteArray): String? {
    val at = if (header[0].toInt() == 1) 32 else 20
    if (header.size < at + 2) throw Unreadable()
    val packed = header.unsigned(at, 2).toInt()
    val letters = listOf(10, 5, 0).map { ((packed shr it) and 0x1f) + 0x60 }
    return letters.takeIf { codes -> codes.all { it in 'a'.code..'z'.code } }?.map { it.toChar() }?.joinToString("")
}
