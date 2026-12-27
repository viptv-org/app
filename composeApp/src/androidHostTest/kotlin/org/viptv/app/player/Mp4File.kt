package org.viptv.app.player

import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

internal object Mp4File {
    fun of(seconds: Int, indexFirst: Boolean, headerSeconds: Int = seconds): ByteArray {
        val type = box("ftyp", "isom".encodeToByteArray() + number(0, 4) + "isom".encodeToByteArray())
        val media = box("mdat", ByteArray(seconds * SPACING))
        val opening = type.size + (if (indexFirst) index(seconds, mediaAt = 0, headerSeconds).size else 0) + 8
        val index = index(seconds, opening, headerSeconds)
        return if (indexFirst) type + index + media else type + media + index
    }

    private fun index(seconds: Int, mediaAt: Int, headerSeconds: Int) = box("moov", box("mvhd", number(0, 12) + number(1_000, 4) + number(headerSeconds * 1_000, 4) + ByteArray(80)),
        box("trak", box("tkhd", number(1, 4) + ByteArray(8) + number(1, 4) + ByteArray(4) + number(headerSeconds * 1_000, 4) + ByteArray(60)),
            box("mdia", box("mdhd", number(0, 12) + number(RATE, 4) + number(headerSeconds * RATE, 4) + hex("55C40000")),
                box("hdlr", number(0, 8) + "soun".encodeToByteArray() + ByteArray(13)),
                box("minf", box("smhd", ByteArray(8)), box("stbl", box("stsd", number(0, 4) + number(1, 4) + sound()),
                    box("stts", number(0, 4) + number(1, 4) + number(seconds, 4) + number(RATE, 4)),
                    box("stsc", number(0, 4) + number(1, 4) + number(1, 4) + number(1, 4) + number(1, 4)),
                    box("stsz", number(0, 4) + number(SAMPLE, 4) + number(seconds, 4)),
                    box("stco", (0 until seconds).fold(number(0, 4) + number(seconds, 4)) { places, second -> places + number(mediaAt + second * SPACING, 4) }))))))

    private fun sound(): ByteArray {
        val config = hex("0502") + hex("1588")
        val decoder = hex("04") + number(13 + config.size, 1) + hex("4015") + ByteArray(11) + config
        val stream = hex("03") + number(3 + decoder.size, 1) + ByteArray(3) + decoder
        return box("mp4a", number(1, 8) + ByteArray(8) + number(1, 2) + number(16, 2) + ByteArray(4) + number(RATE, 2) + ByteArray(2) + box("esds", number(0, 4) + stream))
    }

    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val body = content.fold(ByteArray(0)) { all, part -> all + part }
        return number(body.size + 8, 4) + type.encodeToByteArray() + body
    }

    private const val RATE = 8_000
    private const val SAMPLE = 400
    private const val SPACING = 40_400
}
