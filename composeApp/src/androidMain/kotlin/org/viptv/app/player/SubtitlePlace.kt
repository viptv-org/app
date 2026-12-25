package org.viptv.app.player

import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView

/** Padding that keeps a [width] x [height] subtitle layer on the screen and off the controls, with [textBottom] for text without a place of its own. */
@UnstableApi
internal data class SubtitlePlace(val width: Int, val height: Int, val left: Int, val top: Int, val right: Int, val bottom: Int,
    val textBottom: Float) {
    private val innerWidth = width - left - right
    private val innerHeight = height - top - bottom
    val textStretch: Float get() = height.toFloat() / innerHeight

    /** Media3 scales a picture with the padded layer; it keeps its size here and only moves into view. */
    fun keepPicture(cue: Cue): Cue {
        val bitmap = cue.bitmap ?: return cue
        if (cue.size == Cue.DIMEN_UNSET || cue.position == Cue.DIMEN_UNSET || cue.line == Cue.DIMEN_UNSET || cue.lineType != Cue.LINE_TYPE_FRACTION) return cue
        val wide = cue.size * width
        val tall = if (cue.bitmapHeight == Cue.DIMEN_UNSET) wide * bitmap.height / bitmap.width else cue.bitmapHeight * height
        val x = within(cue.position * width - before(cue.positionAnchor) * wide, wide, left, innerWidth)
        val y = within(cue.line * height - before(cue.lineAnchor) * tall, tall, top, innerHeight)
        return cue.buildUpon().setSize(wide / innerWidth).setBitmapHeight(tall / innerHeight)
            .setPosition(x / innerWidth).setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(y / innerHeight, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build()
    }

    private fun within(at: Float, length: Float, start: Int, room: Int) = (at - start).coerceAtMost(room - length).coerceAtLeast(0f)

    private fun before(anchor: Int) = when (anchor) { Cue.ANCHOR_TYPE_MIDDLE -> .5f; Cue.ANCHOR_TYPE_END -> 1f; else -> 0f }
}

/** The layer sits at [x], [y] in a player of [playerWidth] x [playerHeight], past its edges when the picture fills it. */
@UnstableApi
internal fun subtitlePlace(playerWidth: Int, playerHeight: Int, x: Int, y: Int, width: Int, height: Int, controlsTop: Int?, lift: Float): SubtitlePlace {
    val top = (-y).coerceAtLeast(0)
    val end = minOf(y + height, playerHeight)
    val floor = minOf(end, controlsTop?.coerceAtLeast(playerHeight / 2) ?: playerHeight)
    val bottom = (y + height - floor).coerceIn(0, height - top - 1)
    val gap = SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION * (end - maxOf(y, 0)) / playerHeight
    val rise = captionRise((playerHeight - end).toFloat() / playerHeight + gap, lift,
        captionCovered(0f, playerHeight.toFloat(), controlsTop?.toFloat()), gap)
    val textBottom = (y + height - bottom - playerHeight * (1 - rise)) / (height - top - bottom)
    return SubtitlePlace(width, height, (-x).coerceAtLeast(0), top, (x + width - playerWidth).coerceAtLeast(0), bottom, textBottom.coerceIn(0f, 1f))
}
