package org.viptv.app.player

import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

internal object Mp4File {
    fun of(seconds: Int, indexFirst: Boolean, headerSeconds: Int = seconds, picture: String? = null, extra: ByteArray = ByteArray(0)): ByteArray {
        val type = box("ftyp", "isom".encodeToByteArray() + number(0, 4) + "isom".encodeToByteArray())
        val media = box("mdat", ByteArray(seconds * SPACING))
        val opening = type.size + (if (indexFirst) index(seconds, mediaAt = 0, headerSeconds, picture, extra).size else 0) + 8
        val index = index(seconds, opening, headerSeconds, picture, extra)
        return if (indexFirst) type + index + media else type + media + index
    }

    private fun index(seconds: Int, mediaAt: Int, headerSeconds: Int, picture: String?, extra: ByteArray) = box("moov",
        box("mvhd", number(0, 12) + number(1_000, 4) + number(headerSeconds * 1_000, 4) + ByteArray(80)),
        track(1, "soun", sound(), seconds, mediaAt, headerSeconds),
        picture?.let { track(2, "vide", picture(it), seconds, mediaAt + SAMPLE, headerSeconds, shown = picture != "jpeg") } ?: ByteArray(0), extra)

    private fun track(id: Int, kind: String, format: ByteArray, seconds: Int, mediaAt: Int, headerSeconds: Int, shown: Boolean = true) =
        box("trak", box("tkhd", number(if (shown) 1 else 0, 4) + ByteArray(8) + number(id, 4) + ByteArray(4) + number(headerSeconds * 1_000, 4) + ByteArray(60)),
            box("mdia", box("mdhd", number(0, 12) + number(RATE, 4) + number(headerSeconds * RATE, 4) + hex("55C40000")),
                box("hdlr", number(0, 8) + kind.encodeToByteArray() + ByteArray(13)),
                box("minf", box("smhd", ByteArray(8)), box("stbl", box("stsd", number(0, 4) + number(1, 4) + format),
                    box("stts", number(0, 4) + number(1, 4) + number(seconds, 4) + number(RATE, 4)),
                    box("stsc", number(0, 4) + number(1, 4) + number(1, 4) + number(1, 4) + number(1, 4)),
                    box("stsz", number(0, 4) + number(SAMPLE, 4) + number(seconds, 4)),
                    box("stco", (0 until seconds).fold(number(0, 4) + number(seconds, 4)) { places, second -> places + number(mediaAt + second * SPACING, 4) })))))

    fun picture(format: String) = box(format, number(1, 8) + ByteArray(70) + box("d263", ByteArray(7)))

    fun sound(): ByteArray {
        val config = hex("0502") + hex("1588")
        val decoder = hex("04") + number(13 + config.size, 1) + hex("4015") + ByteArray(11) + config
        val stream = hex("03") + number(3 + decoder.size, 1) + ByteArray(3) + decoder
        return box("mp4a", number(1, 8) + ByteArray(8) + number(1, 2) + number(16, 2) + ByteArray(4) + number(RATE, 2) + ByteArray(2) + box("esds", number(0, 4) + stream))
    }

    fun box(type: String, vararg content: ByteArray): ByteArray {
        val body = content.fold(ByteArray(0)) { all, part -> all + part }
        return number(body.size + 8, 4) + type.encodeToByteArray() + body
    }

    const val RATE = 8_000
    const val SAMPLE = 400
    private const val SPACING = 40_400
}
