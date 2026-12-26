package org.viptv.app.downloads

internal suspend fun containerTracks(ranges: ByteRanges): List<DownloadTrack>? {
    val window = ByteWindow(ranges)
    return try {
        val head = window.at(0, 12)
        when {
            head.unsigned(0, 4) == Matroska.EBML -> matroskaTracks(window)
            head.text(4, 4) in MP4_STARTS -> mp4Tracks(window)
            else -> null
        }
    } catch (_: Unreadable) { null }
}

private const val MAX_ELEMENTS = 256

private suspend fun matroskaTracks(window: ByteWindow): List<DownloadTrack>? {
    var segment = window.element(window.element(0).end)
    repeat(MAX_ELEMENTS) { if (segment.id != Matroska.SEGMENT) segment = window.element(segment.end) }
    if (segment.id != Matroska.SEGMENT) return null
    var listed: Long? = null
    var at = segment.start
    repeat(MAX_ELEMENTS) {
        val element = window.element(at)
        when (element.id) {
            Matroska.TRACKS -> return window.children(element).filter { it.first == Matroska.TRACK_ENTRY }.mapNotNull { matroskaTrack(ebmlChildren(it.second)) }
            Matroska.SEEK_HEAD -> listed = listed ?: listedPosition(window.children(element), Matroska.TRACKS)?.let { segment.start + it }
            Matroska.CLUSTER -> return listed?.let { window.element(it) }?.takeIf { it.id == Matroska.TRACKS }?.let { tracks ->
                window.children(tracks).filter { it.first == Matroska.TRACK_ENTRY }.mapNotNull { matroskaTrack(ebmlChildren(it.second)) }
            }
        }
        at = element.end
    }
    return null
}

private fun matroskaTrack(entry: List<Pair<Long, ByteArray>>): DownloadTrack? {
    val fields = entry.toMap()
    val kind = when (fields[Matroska.TRACK_TYPE]?.let { it.unsigned(0, it.size) }) { 2L -> "audio"; 0x11L -> "subtitle"; else -> return null }
    val language = (fields[Matroska.TRACK_LANGUAGE_TAG] ?: fields[Matroska.TRACK_LANGUAGE])?.let { it.text(0, it.size) }
    return DownloadTrack(kind, downloadTrackLanguage(language), fields[Matroska.TRACK_NAME]?.label(), embedded = true,
        forced = fields[Matroska.TRACK_FORCED]?.let { it.unsigned(0, it.size) } == 1L)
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
