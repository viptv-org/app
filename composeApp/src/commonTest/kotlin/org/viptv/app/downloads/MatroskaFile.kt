package org.viptv.app.downloads

internal object MatroskaFile {
    val EBML = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x84.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 1)

    fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    fun number(value: Int, length: Int) = ByteArray(length) { (value ushr (8 * (length - 1 - it))).toByte() }

    fun element(id: String, content: ByteArray) = hex(id) + byteArrayOf(0x08) + number(content.size, 4) + content
    fun segment(content: ByteArray, sized: Boolean = false) =
        hex("18538067") + (if (sized) hex("01") + number(0, 3) + number(content.size, 4) else hex("01FFFFFFFFFFFFFF")) + content
    fun cluster() = element("1F43B675", ByteArray(50))
    fun tracks(entries: ByteArray) = element("1654AE6B", entries)
    fun videoEntry() = element("AE", element("83", byteArrayOf(1)))
    fun entry(type: Int, language: String? = null, name: String? = null, extra: ByteArray = ByteArray(0)) = element("AE",
        element("83", byteArrayOf(type.toByte())) + (language?.let { element("22B59C", it.encodeToByteArray()) } ?: ByteArray(0)) +
            (name?.let { element("536E", it.encodeToByteArray()) } ?: ByteArray(0)) + extra)

    fun of(vararg listed: DownloadTrack, media: Int = 20_000): ByteArray = EBML + segment(
        tracks(listed.fold(videoEntry()) { entries, track -> entries + entry(if (track.kind == "audio") 2 else 0x11, track.language, track.label) }) +
            element("1F43B675", ByteArray(media)))
}
