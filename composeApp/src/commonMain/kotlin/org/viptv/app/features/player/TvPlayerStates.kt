package org.viptv.app.features.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvActionPadding
import org.viptv.app.components.motionSpec
import org.viptv.app.components.tvBackdropBlur
import org.viptv.app.theme.Palette

@Composable
internal fun BoxScope.TvSkipPrompt(skip: SkipRun, position: Long, scale: Float, activate: () -> Unit) {
    val initial = remember { FocusRequester() }
    val arrival = remember(skip.parts.first().kind, skip.startMillis) { Animatable(0f) }
    val remaining = ((skip.endMillis - position).toDouble() / (skip.endMillis - skip.startMillis).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
    val rail by animateFloatAsState(remaining, motionSpec(tween(200, easing = LinearEasing)), label = "intro remaining")
    val arrivalSpec = motionSpec<Float>(tween(300, easing = CubicBezierEasing(.2f, 0f, 0f, 1f)))
    LaunchedEffect(arrival) { arrival.animateTo(1f, arrivalSpec) }
    LaunchedEffect(arrival) { initial.requestFocus() }
    Box(Modifier.align(Alignment.BottomEnd).padding(end = 96.dp * scale, bottom = 112.dp * scale).heightIn(min = 72.dp * scale)
        .graphicsLayer { alpha = arrival.value; translationY = 16.dp.toPx() * scale * (1f - arrival.value) }) {
        TvAction(Modifier.widthIn(min = 280.dp * scale).heightIn(min = 72.dp * scale), scale, primary = true, requester = initial, activate = activate,
            contentPadding = PaddingValues(horizontal = TvActionPadding * scale)) {
            Icon(Lucide.SkipForward, null, Modifier.size(26.dp * scale), it); Spacer(Modifier.width(12.dp * scale))
            Text(skip.left(position).label, color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp * scale)).drawBehind {
            drawRect(Color(0xFF111113).copy(alpha = .35f), topLeft = Offset(0f, size.height - 4.dp.toPx() * scale),
                size = Size(size.width * rail, 4.dp.toPx() * scale))
        })
    }
}

@Composable
internal fun BoxScope.TvSkippedNotice(skip: SkipRun, scale: Float, undo: () -> Unit) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(skip) { initial.requestFocus() }
    Box(Modifier.align(Alignment.BottomEnd).padding(end = 96.dp * scale, bottom = 112.dp * scale)) {
        TvGlass(12.dp * scale, scale, Palette.text.copy(alpha = .16f))
        Row(Modifier.heightIn(min = 72.dp * scale), verticalAlignment = Alignment.CenterVertically) {
            Text(skip.skippedLabel, Modifier.padding(horizontal = TvActionPadding * scale, vertical = 10.dp * scale), color = Palette.text,
                fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
            TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 160.dp * scale), scale, primary = true, requester = initial, activate = undo,
                contentPadding = PaddingValues(horizontal = TvActionPadding * scale)) {
                Icon(Lucide.Undo2, null, Modifier.size(26.dp * scale), it); Spacer(Modifier.width(12.dp * scale))
                Text(undoSkipLabel, color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// The blurred video is a layer behind the action, not in its modifier chain: any clip in front of it cuts the focus ring.
@Composable
private fun BoxScope.TvGlass(corner: Dp, scale: Float, tint: Color = Color.Transparent) {
    Box(Modifier.matchParentSize().clip(RoundedCornerShape(corner)).tvBackdropBlur(24.dp * scale).background(tint))
}

@Composable
internal fun TvGlassAction(modifier: Modifier, scale: Float,
    requester: FocusRequester? = null, down: FocusRequester? = null, cornerRadius: Dp = 12.dp * scale,
    contentPadding: PaddingValues = PaddingValues(horizontal = TvActionPadding * scale), background: Color = Palette.text.copy(alpha = .16f),
    activate: () -> Unit, checked: Boolean? = null, restingInk: Color = Palette.text, keyPressed: Boolean = false,
    content: @Composable RowScope.(Color) -> Unit) {
    Box {
        TvGlass(cornerRadius, scale)
        TvAction(down?.let { target -> modifier.focusProperties { this.down = target } } ?: modifier, scale,
            requester = requester, activate = activate, contentPadding = contentPadding,
            background = background, cornerRadius = cornerRadius, checked = checked, restingInk = restingInk, keyPressed = keyPressed, content = content)
    }
}
