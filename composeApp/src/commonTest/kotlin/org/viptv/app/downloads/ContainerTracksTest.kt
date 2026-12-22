package org.viptv.app.downloads

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContainerTracksTest {
    private val anime = listOf(
        DownloadTrack("audio", "jpn", null, true),
        DownloadTrack("subtitle", "chi", "简体中文", true),
        DownloadTrack("subtitle", "eng", "Signs & Songs", true),
        DownloadTrack("subtitle", null, null, true),
    )

    @Test fun matroskaListsAudioAndSubtitlesWithLanguagesAndNames() = runTest {
        val tracks = tracks(videoEntry() + entry(2, "jpn") + entry(0x11, "chi", "简体中文") + entry(0x11, "eng", "Signs & Songs") + entry(0x11))
        assertEquals(anime, containerTracks(bytes(EBML + segment(tracks + cluster()))))
    }

    @Test fun matroskaKeepsTheForcedFlagAndPrefersTheLanguageTag() = runTest {
        val tracks = tracks(entry(0x11, "chi", extra = element("22B59D", "zh-Hant".encodeToByteArray()) + element("55AA", byteArrayOf(1))))
        assertEquals(listOf(DownloadTrack("subtitle", "zh-Hant", null, true, forced = true)), containerTracks(bytes(EBML + segment(tracks))))
    }

    @Test fun aTrackListBehindTheMediaIsFoundThroughTheIndex() = runTest {
        val tracks = tracks(entry(2, "jpn"))
        fun index(position: Int) = element("114D9B74", element("4DBB", element("53AB", hex("1654AE6B")) + element("53AC", number(position, 4))))
        val media = element("1F43B675", ByteArray(900_000))
        val file = EBML + segment(index(index(0).size + media.size) + media + tracks)
        var read = 0
        val source = bytes(file)
        assertEquals(listOf(DownloadTrack("audio", "jpn", null, true)), containerTracks { offset, count -> source.read(offset, count).also { read += it.size } })
        assertTrue(read < file.size / 2, "read $read of ${file.size} bytes")
        assertNull(containerTracks(bytes(EBML + segment(media + tracks))))
    }

    @Test fun mp4ListsAudioAndSubtitlesAndLeavesChaptersOut() = runTest {
        val chapters = box("trak", tkhd(4) + media("text", "eng"))
        val video = box("trak", tkhd(1) + box("tref", box("chap", number(4, 4))) + media("vide", "und"))
        val moov = box("moov", box("mvhd", ByteArray(100)) + video + box("trak", tkhd(2) + media("soun", "jpn")) +
            box("trak", tkhd(3) + media("sbtl", "chi") + box("udta", box("name", "简体中文".encodeToByteArray()))) + chapters)
        val expected = listOf(DownloadTrack("audio", "jpn", null, true), DownloadTrack("subtitle", "chi", "简体中文", true))
        val head = box("ftyp", "isom0000".encodeToByteArray())
        assertEquals(expected, containerTracks(bytes(head + moov + box("mdat", ByteArray(100)))))
        assertEquals(expected, containerTracks(bytes(head + box("mdat", ByteArray(200_000)) + moov)))
    }

    @Test fun anMp4TrackWithoutALanguageIsUnknown() = runTest {
        val moov = box("moov", box("trak", tkhd(1) + media("soun", "und")) + box("trak", tkhd(2) + media("sbtl", null)))
        assertEquals(listOf(DownloadTrack("audio", null, null, true), DownloadTrack("subtitle", null, null, true)),
            containerTracks(bytes(box("ftyp", "isom0000".encodeToByteArray()) + moov)))
    }

    @Test fun anythingElseOrACutFileIsUnknown() = runTest {
        assertNull(containerTracks(bytes(ByteArray(1_000) { 0x47 })))
        assertNull(containerTracks(bytes(ByteArray(0))))
        val whole = EBML + segment(tracks(entry(2, "jpn")))
        assertNull(containerTracks(bytes(whole.copyOf(whole.size - 3))))
    }

    private fun bytes(file: ByteArray) = ByteRanges { offset, count ->
        val from = offset.coerceAtMost(file.size.toLong()).toInt()
        file.copyOfRange(from, minOf(from + count, file.size))
    }

    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun number(value: Int, length: Int) = ByteArray(length) { (value ushr (8 * (length - 1 - it))).toByte() }

    private fun element(id: String, content: ByteArray) = hex(id) + byteArrayOf(0x08) + number(content.size, 4) + content
    private fun segment(content: ByteArray) = hex("18538067") + hex("01FFFFFFFFFFFFFF") + content
    private fun cluster() = element("1F43B675", ByteArray(50))
    private fun tracks(entries: ByteArray) = element("1654AE6B", entries)
    private fun videoEntry() = element("AE", element("83", byteArrayOf(1)))
    private fun entry(type: Int, language: String? = null, name: String? = null, extra: ByteArray = ByteArray(0)) = element("AE",
        element("83", byteArrayOf(type.toByte())) + (language?.let { element("22B59C", it.encodeToByteArray()) } ?: ByteArray(0)) +
            (name?.let { element("536E", it.encodeToByteArray()) } ?: ByteArray(0)) + extra)

    private fun box(type: String, content: ByteArray) = number(content.size + 8, 4) + type.encodeToByteArray() + content
    private fun tkhd(id: Int) = box("tkhd", ByteArray(12) + number(id, 4) + ByteArray(68))
    private fun media(handler: String, language: String?) = box("mdia", box("mdhd", ByteArray(20) + packed(language) + ByteArray(2)) +
        box("hdlr", ByteArray(8) + handler.encodeToByteArray() + ByteArray(13)) + box("minf", ByteArray(80_000)))
    private fun packed(language: String?) = number(language?.fold(0) { value, letter -> (value shl 5) or (letter.code - 0x60) } ?: 0, 2)

    private companion object {
        val EBML = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x84.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 1)
    }
}
