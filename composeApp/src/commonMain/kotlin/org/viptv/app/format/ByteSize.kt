package org.viptv.app.format

private const val GIB = 1L shl 30
private const val MIB = 1L shl 20

internal fun gigabytes(bytes: Long): String {
    val gib = bytes.coerceAtLeast(0).toDouble() / GIB
    if (gib >= 100) return kotlin.math.round(gib).toLong().toString()
    val tenths = kotlin.math.round(gib * 10).toLong()
    return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
}

internal fun megabytes(bytes: Long): Long = kotlin.math.round(bytes.coerceAtLeast(0).toDouble() / MIB).toLong()

internal fun sizeLabel(bytes: Long): String = if (bytes < GIB) "${megabytes(bytes)} MB" else "${gigabytes(bytes)} GB"
