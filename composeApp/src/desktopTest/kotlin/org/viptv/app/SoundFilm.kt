package org.viptv.app

import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

internal fun soundFilm(headerSeconds: Int?, seconds: Int): List<ByteArray> {
    val length = headerSeconds?.let { element("4489", number((it * 1_000f).toRawBits(), 4)) } ?: ByteArray(0)
    val sound = MatroskaFile.entry(2, extra = element("D7", number(1, 1)) + element("73C5", number(1, 1)) + element("86", "A_PCM/INT/LIT".encodeToByteArray()) +
        element("E1", element("B5", number(8_000f.toRawBits(), 4)) + element("9F", number(1, 1)) + element("6264", number(16, 1))))
    val opening = MatroskaFile.EBML + MatroskaFile.segment(element("1549A966", element("2AD7B1", number(1_000_000, 3)) + length) + MatroskaFile.tracks(sound))
    return listOf(opening) + (0 until seconds).map { second ->
        element("1F43B675", element("E7", number(second * 1_000, 4)) + element("A3", hex("81") + number(0, 2) + hex("80") + ByteArray(16_000)))
    }
}
