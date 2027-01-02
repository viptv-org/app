package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.player.BufferedRange
import org.viptv.app.player.placeOnTheBar
import org.viptv.app.theme.Palette

private val SeekPreviewInset = 6.dp
private val SeekPreviewGap = 6.dp

@Composable
internal fun PlaybackTimeline(position: Long, duration: Long?, seek: (Long) -> Unit, remaining: Boolean = false,
    skips: List<TvSkipRange> = emptyList(), buffered: List<BufferedRange> = emptyList(), held: (Boolean) -> Unit = {}) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    var hover by remember { mutableStateOf<Float?>(null) }
    var bar by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val length by rememberUpdatedState(duration?.takeIf { it > 0 })
    val latestPosition by rememberUpdatedState(position)
    val latestSeek by rememberUpdatedState(seek)
    val latestHeld by rememberUpdatedState(held)
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun at(fraction: Float?) = fraction?.let { value -> length?.let { placeOnTheBar(value, latestPosition, it) } }
    val target = at(scrub)
    val preview = at(scrub ?: hover)
    val shown = target ?: position
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(playbackTime(shown), fontSize = 12.sp, color = Palette.text)
        BoxWithConstraints(Modifier.weight(1f)
            .pointerInput(rightToLeft) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.lastOrNull() ?: continue
                        when {
                            event.type == PointerEventType.Exit -> hover = null
                            change.pressed || change.type == PointerType.Touch -> hover = null
                            else -> hover = fractionAt(change.position.x, size.width, rightToLeft)
                        }
                    }
                }
            }) {
            PlaybackSlider(value = scrub ?: length?.let { (position.toDouble() / it).toFloat().coerceIn(0f, 1f) } ?: 0f,
                change = { scrub = it }, modifier = Modifier.fillMaxWidth(), enabled = length != null,
                finish = { at(scrub)?.let(seek); scrub = null },
                accent = Palette.accent, segments = skips.timelineSegments(length), buffered = buffered, duration = length)
            if (preview != null) SeekPreviewBubble(playbackTime(preview), scrub ?: hover ?: 0f, maxWidth)
            if (length != null) Box(Modifier.matchParentSize().onPlaced { bar = it }.pointerInput(rightToLeft) {
                seekGestures(rightToLeft, rootX = { bar?.localToRoot(it)?.x ?: it.x }, held = { latestHeld(it) }, follow = { scrub = it },
                    release = { at(it)?.let(latestSeek) })
            })
        }
        Text(length?.let { if (remaining) "-" + playbackTime((it - shown).coerceAtLeast(0)) else playbackTime(it) } ?: "--:--", fontSize = 12.sp, color = Palette.secondary)
    }
}

private fun PointerInputScope.fractionAt(x: Float, width: Int, rightToLeft: Boolean, edge: Dp = SeekPreviewInset): Float {
    val inset = edge.toPx()
    val fraction = ((x - inset) / (width - inset * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
    return if (rightToLeft) 1f - fraction else fraction
}

internal suspend fun PointerInputScope.seekGestures(rightToLeft: Boolean, rootX: (Offset) -> Float, held: (Boolean) -> Unit,
    follow: (Float?) -> Unit, edge: Dp = SeekPreviewInset, release: (Float) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    down.consume()
    // The time labels change width during a drag, which moves the bar under a finger that rests.
    val left = rootX(Offset.Zero)
    val width = size.width
    fun aimed(change: PointerInputChange) = fractionAt(rootX(change.position) - left, width, rightToLeft, edge)
    held(true)
    try {
        val start = if (down.type == PointerType.Mouse) down
            else awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
        val end = if (start != null) {
            follow(aimed(start))
            followToRelease(start.id) { follow(aimed(it)) }
        } else currentEvent.changes.firstOrNull { it.changedToUp() && !it.isOutOfBounds(size, extendedTouchPadding) }
        end?.let { release(aimed(it)) }
    } finally {
        follow(null)
        held(false)
    }
}

private suspend fun AwaitPointerEventScope.followToRelease(pointer: PointerId, follow: (PointerInputChange) -> Unit): PointerInputChange? {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer }
        if (change == null || change.isConsumed) return null
        val lifted = change.changedToUp()
        change.consume()
        if (lifted) return change
        follow(change)
    }
}

@Composable
private fun BoxScope.SeekPreviewBubble(text: String, fraction: Float, trackWidth: Dp) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"))
    val size = measurer.measure(text, style).size
    val chipWidth = with(density) { size.width.toDp() } + 16.dp
    val chipHeight = with(density) { size.height.toDp() } + 8.dp
    val x = (SeekPreviewInset + (trackWidth - SeekPreviewInset * 2) * fraction - chipWidth / 2)
        .coerceIn(0.dp, (trackWidth - chipWidth).coerceAtLeast(0.dp))
    Box(Modifier.align(Alignment.CenterStart).offset(x = x, y = -(chipHeight / 2 + SeekPreviewGap + PlaybackTrackHeight / 2))
        .clip(RoundedCornerShape(6.dp)).background(Palette.raised, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(text, style = style, color = Palette.text, maxLines = 1)
    }
}

internal fun playbackTime(millis: Long): String {
    val seconds = millis.coerceAtLeast(0) / 1000
    val minutes = seconds / 60
    return if (minutes >= 60) "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
    else "$minutes:${(seconds % 60).toString().padStart(2, '0')}"
}

internal fun playbackSpeed(value: Double) = value.toString().removeSuffix(".0") + "×"