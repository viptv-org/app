package org.viptv.app.player.mpv

import org.viptv.app.player.FileSize
import org.viptv.app.player.endsAtACut

private const val WHOLE_FILE = .95

// mpv reports a broken read as the end of the file, and a failed seek as the end of the title.
internal class MpvSourceEnd {
    private var size = 0L
    private var gone = false
    val sized: Boolean get() = size > 0

    fun observe(fileSize: Long?) {
        gone = size > 0 && (fileSize ?: 0) <= 0
        size = maxOf(size, fileSize ?: 0)
    }

    fun mayBeReadWhole(lastByte: Long?, bytesAhead: Long): Boolean =
        !gone && (size == 0L || lastByte == null || lastByte + bytesAhead >= size * WHOLE_FILE)

    fun isCut(placeMillis: Long, readToMillis: Long?, lastByte: Long?, declaredMillis: Long?): Boolean {
        if (readToMillis == null) return endsAtACut(placeMillis, declaredMillis, FileSize.Undeclared, damaged = true)
        val read = when {
            size == 0L || lastByte == null || lastByte > size -> FileSize.Undeclared
            lastByte < size * WHOLE_FILE -> FileSize.RunsPast
            else -> FileSize.Whole
        }
        return endsAtACut(readToMillis, declaredMillis, read, damaged = gone && read != FileSize.Whole)
    }
}
