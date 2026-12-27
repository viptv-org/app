package org.viptv.app.player

internal enum class FileSize { Whole, RunsPast, Undeclared }

internal const val CUT_SHORT_MILLIS = 60_000L
internal const val SOURCE_CUT = "source_cut"

internal fun endsAtACut(reachedMillis: Long, declaredMillis: Long?, size: FileSize, damaged: Boolean): Boolean {
    val sign = damaged || size == FileSize.RunsPast
    if (declaredMillis == null) return sign
    return declaredMillis - reachedMillis >= CUT_SHORT_MILLIS && (sign || size == FileSize.Undeclared)
}
