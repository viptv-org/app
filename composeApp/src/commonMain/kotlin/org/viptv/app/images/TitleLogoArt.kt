package org.viptv.app.images

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import coil3.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import org.viptv.app.theme.Palette
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

internal expect fun logoImage(bitmap: Bitmap): ImageBitmap
internal expect fun logoBitmap(image: ImageBitmap): Bitmap

internal object TitleLogoArt : Transformation() {
    override val cacheKey = "viptv-title-logo-art-v1"
    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val trimmed = trimLogoBitmap(input)
        val image = logoImage(trimmed)
        val art = titleLogoArt(image)
        return if (art === image) trimmed else logoBitmap(art)
    }
}

internal fun titleLogoArt(logo: ImageBitmap): ImageBitmap = when (logo.argb()?.let { logoLook(logo.width, logo.height, it) }) {
    LogoLook.AsDrawn -> logo
    LogoLook.Light -> ImageBitmap(logo.width, logo.height).also { light ->
        Canvas(light).drawImage(logo, Offset.Zero, Paint().apply { colorFilter = ColorFilter.tint(Palette.text) })
    }
    LogoLook.TextTitle, null -> ImageBitmap(1, 1)
}

private fun ImageBitmap.argb(): IntArray? =
    try { IntArray(width * height).also { readPixels(it) } } catch (_: RuntimeException) { null }

// TitleLogoArt answers with one transparent pixel when the title has to be text, so the answer is cached like any logo.
internal val Painter.isBlankLogo: Boolean get() = intrinsicSize.let { it.width <= 1f && it.height <= 1f }

internal enum class LogoLook { AsDrawn, Light, TextTitle }

private const val CopyWidth = 512
private const val CopyHeight = 192
private const val ReadableContrast = 1.5f
private const val SolidAlpha = 0.5f
private const val CellsPerHeight = 6
private const val OccupiedCell = 0.05f
private const val ReadableCell = 0.1f
private const val ReadableArea = 0.4f
private const val ReadableWidth = 0.7f
private const val OneColourTolerance = 24
private const val OneColourShare = 0.9f
private const val FilledBox = 0.9f

internal fun logoLook(width: Int, height: Int, argb: IntArray): LogoLook {
    val copy = LogoCopy(width, height, argb)
    if (copy.visible == 0) return LogoLook.TextTitle
    if (copy.nameIsReadable()) return LogoLook.AsDrawn
    return if (copy.isOneColour() && copy.visible < copy.size * FilledBox) LogoLook.Light else LogoLook.TextTitle
}

private class LogoCopy(sourceWidth: Int, sourceHeight: Int, argb: IntArray) {
    private val shrink = max(1f, max(sourceWidth / CopyWidth.toFloat(), sourceHeight / CopyHeight.toFloat()))
    private val width = max(1, (sourceWidth / shrink).roundToInt())
    private val height = max(1, (sourceHeight / shrink).roundToInt())
    val size = width * height
    private val colour = IntArray(size)
    private val readable = BooleanArray(size)
    private val solidDark = BooleanArray(size)
    var visible = 0
        private set

    init {
        val alpha = LongArray(size); val red = LongArray(size); val green = LongArray(size); val blue = LongArray(size)
        val samples = IntArray(size)
        val column = IntArray(sourceWidth) { (it.toLong() * width / sourceWidth).toInt() }
        for (y in 0 until sourceHeight) {
            val row = (y.toLong() * height / sourceHeight).toInt() * width
            for (x in 0 until sourceWidth) {
                val at = row + column[x]
                samples[at]++
                val pixel = argb[y * sourceWidth + x]
                val a = pixel ushr 24
                if (a == 0) continue
                alpha[at] += a.toLong()
                red[at] += (a * (pixel shr 16 and 0xFF)).toLong()
                green[at] += (a * (pixel shr 8 and 0xFF)).toLong()
                blue[at] += (a * (pixel and 0xFF)).toLong()
            }
        }
        val ground = Palette.background
        val groundLight = ground.luminance() + 0.05f
        for (at in 0 until size) {
            if (alpha[at] == 0L) continue
            val opacity = alpha[at] / (255f * samples[at])
            fun over(sum: Long, under: Float) = linear[(sum / (255f * samples[at]) + under * 255f * (1f - opacity)).roundToInt().coerceIn(0, 255)]
            val light = 0.2126f * over(red[at], ground.red) + 0.7152f * over(green[at], ground.green) +
                0.0722f * over(blue[at], ground.blue) + 0.05f
            readable[at] = max(light, groundLight) / min(light, groundLight) >= ReadableContrast
            solidDark[at] = !readable[at] && opacity >= SolidAlpha
            if (!readable[at] && !solidDark[at]) continue
            visible++
            colour[at] = ((red[at] / alpha[at]).toInt() shl 16) or ((green[at] / alpha[at]).toInt() shl 8) or (blue[at] / alpha[at]).toInt()
        }
    }

    private fun isVisible(at: Int) = readable[at] || solidDark[at]

    fun nameIsReadable(): Boolean {
        val cell = max(4, (height / CellsPerHeight.toFloat()).roundToInt())
        var occupied = 0; var occupiedReadable = 0; var columns = 0; var columnsReadable = 0
        for (left in 0 until width step cell) {
            var columnOccupied = false; var columnReadable = false
            for (top in 0 until height step cell) {
                val right = min(left + cell, width); val bottom = min(top + cell, height)
                var seen = 0; var read = 0
                for (y in top until bottom) for (x in left until right) {
                    val at = y * width + x
                    if (isVisible(at)) seen++
                    if (readable[at]) read++
                }
                if (seen == 0 || seen < (right - left) * (bottom - top) * OccupiedCell) continue
                columnOccupied = true
                occupied += seen
                if (read >= seen * ReadableCell) { columnReadable = true; occupiedReadable += seen }
            }
            if (columnOccupied) columns++
            if (columnReadable) columnsReadable++
        }
        if (occupied == 0) return readable.any { it }
        return occupiedReadable >= occupied * ReadableArea && columnsReadable >= columns * ReadableWidth
    }

    fun isOneColour(): Boolean {
        val red = median(16); val green = median(8); val blue = median(0)
        val same = (0 until size).count { at ->
            isVisible(at) && abs(channel(at, 16) - red) <= OneColourTolerance &&
                abs(channel(at, 8) - green) <= OneColourTolerance && abs(channel(at, 0) - blue) <= OneColourTolerance
        }
        return same >= visible * OneColourShare
    }

    private fun channel(at: Int, shift: Int) = colour[at] shr shift and 0xFF

    private fun median(shift: Int): Int {
        val counts = IntArray(256)
        for (at in 0 until size) if (isVisible(at)) counts[channel(at, shift)]++
        var left = visible / 2
        return counts.indexOfFirst { left -= it; left < 0 }
    }
}

private val linear = FloatArray(256) {
    val value = it / 255f
    if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)
}
