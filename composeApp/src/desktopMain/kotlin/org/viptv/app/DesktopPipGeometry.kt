package org.viptv.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class PipRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
}

internal enum class PipGrip(val horizontal: Int, val vertical: Int) {
    Top(0, -1), Bottom(0, 1), Left(-1, 0), Right(1, 0),
    TopLeft(-1, -1), TopRight(1, -1), BottomLeft(-1, 1), BottomRight(1, 1),
}

internal const val PipFirstSize = 480
internal const val PipMargin = 24
private const val PipMinWidth = 240
private const val PipMinHeight = 100
private const val GrabWidth = 64
private const val GrabHeight = 36
private val PipShapes = 0.2..5.0

internal fun pipShape(aspect: Double?): Double = aspect?.takeIf { it.isFinite() && it > 0 }?.coerceIn(PipShapes) ?: (16.0 / 9)

internal fun pipWidths(shape: Double, screen: PipRect): IntRange {
    val largest = minOf(screen.width.toDouble(), screen.height * shape).roundToInt().coerceAtLeast(1)
    return maxOf(PipMinWidth, (PipMinHeight * shape).roundToInt()).coerceAtMost(largest)..largest
}

private fun sized(width: Int, shape: Double) = width to (width / shape).roundToInt().coerceAtLeast(1)

internal fun firstPip(shape: Double, free: PipRect): PipRect {
    val wanted = if (shape < 1) (PipFirstSize * shape).roundToInt() else PipFirstSize
    val (width, height) = sized(wanted.coerceIn(pipWidths(shape, free)), shape)
    return PipRect(maxOf(free.x, free.right - PipMargin - width), maxOf(free.y, free.bottom - PipMargin - height), width, height)
}

internal fun resizePip(start: PipRect, grip: PipGrip, dx: Int, dy: Int, shape: Double, screen: PipRect): PipRect {
    val across = start.width + dx * grip.horizontal
    val down = ((start.height + dy * grip.vertical) * shape).roundToInt()
    val wanted = when {
        grip.vertical == 0 -> across
        grip.horizontal == 0 -> down
        abs(across - start.width) >= abs(down - start.width) -> across
        else -> down
    }
    val (width, height) = sized(wanted.coerceIn(pipWidths(shape, screen)), shape)
    return PipRect(if (grip.horizontal < 0) start.right - width else start.x, if (grip.vertical < 0) start.bottom - height else start.y, width, height)
}

internal fun reshapePip(rect: PipRect, shape: Double, screen: PipRect): PipRect {
    val (width, height) = sized(rect.width.coerceIn(pipWidths(shape, screen)), shape)
    val right = rect.x + rect.right > screen.x + screen.right
    val bottom = rect.y + rect.bottom > screen.y + screen.bottom
    return PipRect(if (right) rect.right - width else rect.x, if (bottom) rect.bottom - height else rect.y, width, height)
}

internal fun screenOf(rect: PipRect, screens: List<PipRect>): PipRect = screens.maxByOrNull { rect.sharedWith(it) }
    ?.takeIf { rect.sharedWith(it) > 0 } ?: screens.minBy { rect.awayFrom(it) }

internal fun placePip(remembered: PipRect?, shape: Double, screens: List<PipRect>): PipRect {
    if (remembered == null) return firstPip(shape, screens.first())
    val screen = screenOf(remembered, screens)
    val rect = reshapePip(remembered, shape, screen)
    val band = rect.copy(height = GrabHeight)
    if (screens.any { band.acrossOf(it) >= GrabWidth && band.downOf(it) >= GrabHeight }) return rect
    return rect.copy(x = rect.x.coerceIn(screen.x, screen.right - rect.width), y = rect.y.coerceIn(screen.y, screen.bottom - rect.height))
}

private fun PipRect.acrossOf(other: PipRect) = (minOf(right, other.right) - maxOf(x, other.x)).coerceAtLeast(0)
private fun PipRect.downOf(other: PipRect) = (minOf(bottom, other.bottom) - maxOf(y, other.y)).coerceAtLeast(0)
private fun PipRect.sharedWith(other: PipRect) = acrossOf(other).toLong() * downOf(other)
private fun PipRect.awayFrom(other: PipRect): Double {
    val across = maxOf(other.x - right, x - other.right, 0)
    val down = maxOf(other.y - bottom, y - other.bottom, 0)
    return hypot(across.toDouble(), down.toDouble())
}
