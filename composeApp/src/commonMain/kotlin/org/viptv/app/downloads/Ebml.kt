package org.viptv.app.downloads

internal fun interface ByteRanges {
    suspend fun read(offset: Long, count: Int): ByteArray
}

internal class Unreadable : Exception()

internal class ByteWindow(private val ranges: ByteRanges, private val windowBytes: Int = 64 * 1024) {
    private var start = 0L
    private var bytes = ByteArray(0)

    suspend fun at(offset: Long, count: Int): ByteArray = upTo(offset, count).also { if (it.size < count) throw Unreadable() }

    suspend fun upTo(offset: Long, count: Int): ByteArray {
        if (offset < start || offset + count > start + bytes.size) {
            bytes = ranges.read(offset, maxOf(count, windowBytes))
            start = offset
        }
        val from = (offset - start).toInt()
        return bytes.copyOfRange(from, minOf(from + count, bytes.size))
    }
}

internal object Matroska {
    const val EBML = 0x1A45DFA3L
    const val SEGMENT = 0x18538067L
    const val SEEK_HEAD = 0x114D9B74L
    const val SEEK = 0x4DBBL
    const val SEEK_ID = 0x53ABL
    const val SEEK_POSITION = 0x53ACL
    const val INFO = 0x1549A966L
    const val TIMESTAMP_SCALE = 0x2AD7B1L
    const val DURATION = 0x4489L
    const val TRACKS = 0x1654AE6BL
    const val TRACK_ENTRY = 0xAEL
    const val TRACK_NUMBER = 0xD7L
    const val TRACK_TYPE = 0x83L
    const val TRACK_DEFAULT = 0x88L
    const val TRACK_NAME = 0x536EL
    const val TRACK_LANGUAGE = 0x22B59CL
    const val TRACK_LANGUAGE_TAG = 0x22B59DL
    const val TRACK_FORCED = 0x55AAL
    const val CLUSTER = 0x1F43B675L
    const val TIMESTAMP = 0xE7L
    const val SIMPLE_BLOCK = 0xA3L
    const val BLOCK_GROUP = 0xA0L
    const val BLOCK = 0xA1L
    const val REFERENCE_BLOCK = 0xFBL
    const val ENCRYPTED_BLOCK = 0xAFL
    const val POSITION = 0xA7L
    const val PREVIOUS_SIZE = 0xABL
    const val SILENT_TRACKS = 0x5854L
    const val CUES = 0x1C53BB6BL
    const val CUE_POINT = 0xBBL
    const val CUE_TIME = 0xB3L
    const val CUE_TRACK_POSITIONS = 0xB7L
    const val CUE_TRACK = 0xF7L
    const val CUE_CLUSTER_POSITION = 0xF1L
    const val CHAPTERS = 0x1043A770L
    const val TAGS = 0x1254C367L
    const val ATTACHMENTS = 0x1941A469L
    const val VOID = 0xECL
    const val CRC = 0xBFL
}

internal class EbmlElement(val id: Long, val start: Long, val size: Long?) {
    val end: Long get() = start + (size ?: throw Unreadable())
}

internal suspend fun ByteWindow.element(offset: Long): EbmlElement = ebmlElement(upTo(offset, ELEMENT_HEADER_BYTES), 0, offset)

internal suspend fun ByteWindow.children(parent: EbmlElement): List<Pair<Long, ByteArray>> {
    val size = parent.size?.takeIf { it <= MAX_LIST_BYTES } ?: throw Unreadable()
    return ebmlChildren(at(parent.start, size.toInt()))
}

internal fun ebmlChildren(bytes: ByteArray): List<Pair<Long, ByteArray>> = buildList {
    var at = 0
    while (at < bytes.size) {
        val child = ebmlElement(bytes, at, 0)
        if (child.end > bytes.size) throw Unreadable()
        add(child.id to bytes.copyOfRange(child.start.toInt(), child.end.toInt()))
        at = child.end.toInt()
    }
}

internal fun listedPosition(seekHead: List<Pair<Long, ByteArray>>, id: Long): Long? =
    seekHead.filter { it.first == Matroska.SEEK }.map { ebmlChildren(it.second).toMap() }
        .firstOrNull { entry -> entry[Matroska.SEEK_ID]?.number() == id }?.get(Matroska.SEEK_POSITION)?.number()

internal fun ByteArray.unsigned(from: Int, count: Int): Long =
    (from until from + count).fold(0L) { value, index -> (value shl 8) or (this[index].toLong() and 0xff) }

internal fun ByteArray.number(): Long = unsigned(0, size)

internal fun ByteArray.text(from: Int, count: Int): String = decodeToString(from, from + count).substringBefore('\u0000')

internal fun vintLength(bytes: ByteArray, at: Int, limit: Int): Int {
    if (at >= bytes.size) throw Unreadable()
    val length = (bytes[at].toInt() and 0xff).countLeadingZeroBits() - 23
    if (length > limit || at + length > bytes.size) throw Unreadable()
    return length
}

private fun ebmlElement(bytes: ByteArray, from: Int, base: Long): EbmlElement {
    val idLength = vintLength(bytes, from, 4)
    val sizeAt = from + idLength
    val sizeLength = vintLength(bytes, sizeAt, 8)
    val mask = (1L shl (7 * sizeLength)) - 1
    val size = bytes.unsigned(sizeAt, sizeLength) and mask
    return EbmlElement(bytes.unsigned(from, idLength), base + sizeAt + sizeLength, size.takeIf { it != mask })
}

private const val ELEMENT_HEADER_BYTES = 12
private const val MAX_LIST_BYTES = 4L shl 20
