package org.viptv.app.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette
import kotlin.math.ceil

private val SegmentInset = 20.dp
private val SegmentInsetMinimum = 8.dp
private val SegmentLabel = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

private class SegmentFit(val shares: List<Float> = emptyList(), val oneLine: Boolean = true, val stacked: Boolean = false) {
    val natural get() = shares.isEmpty() && !stacked
}

@Composable
private fun rememberSegmentFit(labels: List<String>, room: Dp, full: Boolean): SegmentFit {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.merge(SegmentLabel)
    return remember(labels, room, full, style, density, measurer) {
        val available = with(density) { room.toPx() }
        val inset = with(density) { SegmentInset.toPx() } * 2
        val least = with(density) { SegmentInsetMinimum.toPx() } * 2
        fun shares(needed: List<Float>): List<Float>? {
            val spare = (available - needed.sum()) / labels.size
            return if (spare < least) null else needed.map { it + minOf(spare, inset) }
        }
        val layouts = labels.map { measurer.measure(it, style, maxLines = 1, softWrap = false) }
        val lines = layouts.map { it.size.width + 1f }
        if (!full && lines.sum() + inset * labels.size <= available) return@remember SegmentFit()
        val whole = shares(lines)
        val wrapped = whole ?: shares(layouts.map { ceil(it.multiParagraph.minIntrinsicWidth) + 1f })
        SegmentFit(wrapped.orEmpty(), oneLine = whole != null, stacked = wrapped == null)
    }
}

@Composable
internal fun SegmentedControl(labels: List<String>, selected: Int, select: (Int) -> Unit,
    modifier: Modifier = Modifier, down: FocusRequester? = null, up: FocusRequester? = null,
    entry: FocusRequester? = null) {
    BoxWithConstraints(modifier) {
        val tv = LocalTvFocusAnchoring.current
        val scale = if (tv) LocalTvScale.current else 1f
        val height = if (tv) 56.dp * scale else TapTargetMinimum
        val track = 4.dp * scale
        val fit = if (tv) SegmentFit() else rememberSegmentFit(labels, maxWidth - track * 2, full = maxWidth < 640.dp)
        val inset = when { tv -> 28.dp * scale; fit.natural -> SegmentInset; else -> SegmentInsetMinimum }
        val own = remember(labels.size) { List(labels.size) { FocusRequester() } }
        val segment: @Composable (Int, Modifier) -> Unit = { index, place ->
            val target = if (!tv && index == selected && entry != null) place.focusRequester(entry) else place
            Segment(labels[index], index == selected, tv, scale, target, inset, height, track, fit.oneLine,
                if (index == selected) entry ?: own[index] else own[index], down, up) { select(index) }
        }
        val frame = Modifier.then(if (fit.natural) Modifier else Modifier.fillMaxWidth()).heightIn(min = height)
            .background(Palette.surface, if (tv) RoundedCornerShape(50) else RoundedCornerShape(height / 2)).padding(horizontal = track)
        if (fit.stacked) Column(frame) { labels.indices.forEach { segment(it, Modifier.fillMaxWidth()) } }
        else Row(frame.then(if (tv) Modifier.focusGroup() else Modifier).then(if (fit.oneLine) Modifier else Modifier.height(IntrinsicSize.Min)),
            verticalAlignment = Alignment.CenterVertically) {
            labels.indices.forEach { index ->
                val share = fit.shares.getOrNull(index)?.let { Modifier.weight(it) } ?: Modifier
                segment(index, if (fit.oneLine) share else share.fillMaxHeight())
            }
        }
    }
}

@Composable
private fun Segment(label: String, selected: Boolean, tv: Boolean, scale: Float, place: Modifier, inset: Dp,
    height: Dp, track: Dp, oneLine: Boolean, own: FocusRequester?, down: FocusRequester?, up: FocusRequester?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val light = focused || selected && !tv
    val fill by animateColorAsState(when { light -> Palette.text; selected -> Palette.surface3; else -> Color.Transparent },
        tween(120), label = "Segment fill")
    val ink by animateColorAsState(when { light -> Palette.background; selected -> Palette.text; else -> Palette.secondary },
        tween(120), label = "Segment ink")
    Row(place.heightIn(min = height)
        .then(if (tv && own != null) Modifier.focusRequester(own)
            .then(if (down == null && up == null) Modifier else Modifier.focusProperties {
                down?.let { this.down = it }
                up?.let { this.up = it }
            })
            .onFocusLook { focused = it } else Modifier)
        .pointerSelectable(selected, role = Role.Tab, shape = shape, onClick = onClick)
        .padding(vertical = track)
        .clip(shape).background(fill).padding(horizontal = inset, vertical = if (tv) 8.dp * scale else 0.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Text(label, color = ink, fontSize = if (tv) (22 * scale).sp else SegmentLabel.fontSize, fontWeight = SegmentLabel.fontWeight,
            textAlign = TextAlign.Center, lineHeight = if (oneLine) TextUnit.Unspecified else 18.sp,
            maxLines = if (oneLine) 1 else Int.MAX_VALUE, softWrap = !oneLine)
    }
}
