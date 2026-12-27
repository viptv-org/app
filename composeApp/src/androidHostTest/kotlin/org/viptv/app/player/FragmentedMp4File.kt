package org.viptv.app.player

import org.viptv.app.downloads.MatroskaFile.number
import org.viptv.app.player.Mp4File.RATE
import org.viptv.app.player.Mp4File.SAMPLE
import org.viptv.app.player.Mp4File.box

internal object FragmentedMp4File {
    enum class Index { None, First, Last }

    val opening = opening()

    private fun opening(picture: String? = null) = box("ftyp", "iso5".encodeToByteArray() + number(0, 4) + "iso5".encodeToByteArray()) + box("moov",
        box("mvhd", number(0, 12) + number(1_000, 4) + ByteArray(84)),
        track(1, "soun", Mp4File.sound()), picture?.let { track(2, "vide", Mp4File.picture(it)) } ?: ByteArray(0),
        box("mvex", box("trex", number(0, 4) + number(1, 4) + number(1, 4) + ByteArray(12))))

    private fun track(id: Int, kind: String, format: ByteArray) =
        box("trak", box("tkhd", number(1, 4) + ByteArray(8) + number(id, 4) + ByteArray(68)),
            box("mdia", box("mdhd", number(0, 12) + number(RATE, 4) + number(0, 4) + number(0x55C40000, 4)),
                box("hdlr", number(0, 8) + kind.encodeToByteArray() + ByteArray(13)),
                box("minf", box("smhd", ByteArray(8)), box("stbl", box("stsd", number(0, 4) + number(1, 4) + format),
                    box("stts", ByteArray(8)), box("stsc", ByteArray(8)), box("stsz", ByteArray(12)), box("stco", ByteArray(8))))))

    fun fragments(seconds: IntRange) = seconds.map(::fragment).joined()

    fun of(seconds: Int, index: Index, picture: String? = null): ByteArray {
        val opening = opening(picture)
        val fragments = (0 until seconds).map(::fragment)
        val starts = fragments.runningFold(opening.size) { at, fragment -> at + fragment.size }
        val first = if (index == Index.First) listOf(sidx(fragments)) else emptyList()
        val last = if (index == Index.Last) listOf(mfra(starts.dropLast(1))) else emptyList()
        return (listOf(opening) + first + fragments + last).joined()
    }

    private fun fragment(second: Int): ByteArray {
        fun moof(mediaAt: Int) = box("moof", box("mfhd", number(0, 4) + number(second + 1, 4)),
            box("traf", box("tfhd", number(0x020000, 4) + number(1, 4)), box("tfdt", number(0, 4) + number(second * RATE, 4)),
                box("trun", number(0x000301, 4) + number(1, 4) + number(mediaAt, 4) + number(RATE, 4) + number(SAMPLE, 4))))
        return moof(moof(0).size + 8) + box("mdat", ByteArray(SPACING))
    }

    private fun sidx(fragments: List<ByteArray>) = box("sidx", number(0, 4) + number(1, 4) + number(RATE, 4) + ByteArray(10) + number(fragments.size, 2) +
        fragments.map { number(it.size, 4) + number(RATE, 4) + number(0x90000000.toInt(), 4) }.joined())

    private fun mfra(starts: List<Int>): ByteArray {
        val places = box("tfra", number(0, 4) + number(1, 4) + number(0, 4) + number(starts.size, 4) +
            starts.mapIndexed { second, start -> number(second * RATE, 4) + number(start, 4) + byteArrayOf(1, 1, 1) }.joined())
        return box("mfra", places, box("mfro", number(0, 4) + number(places.size + 24, 4)))
    }

    private const val SPACING = 40_400
}
