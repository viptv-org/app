package org.viptv.app.player

import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

internal object FilmFile {
    const val SECONDS = 120

    fun of(picture: String? = "avc1", sound: Boolean = false): ByteArray {
        val opening = type.size + 8
        val sounds = if (sound) SoundFrame.repeated(SOUNDS) else ByteArray(0)
        val pictures = if (picture == null) ByteArray(0) else (0 until SECONDS).map { pictureOf(it) }.joined()
        fun index(mediaAt: Int) = box("moov", box("mvhd", number(0, 12), number(1_000, 4), number(SECONDS * 1_000, 4), hex("0001000001000000"), ByteArray(8), Upright, ByteArray(24), number(3, 4)),
            if (sound) track(1, "soun", SOUND_RATE, box("smhd", ByteArray(8)), soundFormat(), SOUNDS, SOUND_LENGTH, SoundFrame.size, listOf(mediaAt)) else ByteArray(0),
            if (picture != null) track(2, "vide", 1, box("vmhd", number(1, 4), ByteArray(8)), pictureFormat(picture), SECONDS, 1, PICTURE_BYTES,
                (0 until SECONDS).map { mediaAt + sounds.size + it * SPACING }) else ByteArray(0))
        return type + index(opening + index(0).size) + box("mdat", sounds, pictures)
    }

    fun ByteArray.pictureAt(second: Int): Int = size - (SECONDS - second) * SPACING

    private fun pictureOf(second: Int) = (number(Pictures[0].size, 4) + Pictures[second % 2]).copyOf(SPACING)

    private fun track(id: Int, kind: String, rate: Int, header: ByteArray, format: ByteArray, count: Int, length: Int, bytes: Int, places: List<Int>) =
        box("trak", box("tkhd", number(3, 4), ByteArray(8), number(id, 4), ByteArray(4), number(SECONDS * 1_000, 4), ByteArray(12), number(if (kind == "soun") 0x0100 else 0, 2), ByteArray(2), Upright,
            number(if (kind == "vide") SIZE shl 16 else 0, 4), number(if (kind == "vide") SIZE shl 16 else 0, 4)),
            box("mdia", box("mdhd", number(0, 12), number(rate, 4), number(SECONDS * rate, 4), hex("55C40000")),
                box("hdlr", number(0, 8), kind.encodeToByteArray(), ByteArray(13)),
                box("minf", header, box("dinf", box("dref", number(0, 4), number(1, 4), box("url ", number(1, 4)))),
                    box("stbl", box("stsd", number(0, 4), number(1, 4), format),
                        box("stts", number(0, 4), number(1, 4), number(count, 4), number(length, 4)),
                        box("stsc", number(0, 4), number(1, 4), number(1, 4), number(count / places.size, 4), number(1, 4)),
                        box("stsz", number(0, 4), number(bytes, 4), number(count, 4)),
                        box("stco", number(0, 4), number(places.size, 4), places.map { number(it, 4) }.joined())))))

    private fun pictureFormat(name: String) = box(name, number(1, 8), ByteArray(16), number(SIZE, 2), number(SIZE, 2), hex("0048000000480000"), ByteArray(4), number(1, 2), ByteArray(32), hex("0018FFFF"),
        box("avcC", hex("0142C00AFFE1"), number(Sequence.size, 2), Sequence, number(1, 1), number(Parameters.size, 2), Parameters))

    private fun soundFormat(): ByteArray {
        val decoder = hex("04114015") + ByteArray(11) + hex("05021588")
        val stream = hex("03") + number(decoder.size + 6, 1) + number(1, 2) + number(0, 1) + decoder + hex("060102")
        return box("mp4a", number(1, 8), ByteArray(8), number(1, 2), number(16, 2), ByteArray(4), number(SOUND_RATE, 2), ByteArray(2), box("esds", number(0, 4), stream))
    }

    private fun box(type: String, vararg content: ByteArray): ByteArray = content.asList().joined().let { number(it.size + 8, 4) + type.encodeToByteArray() + it }

    private fun List<ByteArray>.joined(): ByteArray {
        val all = ByteArray(sumOf { it.size })
        fold(0) { at, part -> part.copyInto(all, at); at + part.size }
        return all
    }

    private fun ByteArray.repeated(times: Int) = List(times) { this }.joined()

    private val type = box("ftyp", "isom".encodeToByteArray(), number(512, 4), "isomavc1mp41".encodeToByteArray())
    private val Upright = hex("000100000000000000000000000000000001000000000000000000000000000040000000")
    private val Sequence = hex("6742C00ADC426C044000000300400000030083C489E0")
    private val Parameters = hex("68CE0F2C80")
    private val Pictures = listOf(hex("65888404BC98A000202F2727275D75D75D75D75D75D780"), hex("658882017F2628000822C9C9C9D75D75D75D75D75D75E0"))
    private val SoundFrame = hex("01182007")
    private const val SIZE = 64
    private const val PICTURE_BYTES = 27
    private const val SPACING = 20_000
    private const val SOUND_RATE = 8_000
    private const val SOUND_LENGTH = 1_024
    private const val SOUNDS = SECONDS * SOUND_RATE / SOUND_LENGTH
}
