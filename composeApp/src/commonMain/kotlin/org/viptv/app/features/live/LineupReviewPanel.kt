package org.viptv.app.features.live

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import org.viptv.app.components.*
import org.viptv.app.components.OutlinedButton
import org.viptv.app.state.*
import org.viptv.app.theme.Palette

private const val ReviewTitle = "Review missing channels"

// A disabled action can retain keyboard focus, so its click target can outlive a pending write.
@Composable
internal fun Modifier.blockPendingPress(enabled: Boolean): Modifier {
    val active by rememberUpdatedState(enabled)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!active) {
                down.consume()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

@Composable
internal fun ReviewEntry(controls: ReviewControls, state: LiveOrganizeState, scale: Float?) {
    val pending = state.review?.saving != null
    val modifier = Modifier.focusRequester(controls.opener).blockPendingPress(!state.busy)
        .then(if (pending) Modifier.semantics { disabled() } else Modifier)
    if (scale == null) {
        OutlinedButton(controls.open, modifier.heightIn(min = 48.dp), enabled = !state.busy || pending) {
            Text(ReviewTitle, fontWeight = FontWeight.SemiBold)
        }
    } else {
        val shape = RoundedCornerShape(16.dp * scale)
        TvAction(modifier.heightIn(min = 80.dp * scale).border(1.dp, Palette.secondary, shape),
            scale, enabled = !state.busy, keepFocus = pending, background = Color.Transparent,
            cornerRadius = 16.dp * scale, activate = controls.open) { ink ->
            Text(ReviewTitle, color = ink, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun LineupReviewPanel(
    review: LineupReview?,
    controls: ReviewControls,
    television: Boolean,
    submit: (LineupReview, ReviewAction) -> Unit,
) {
    val visible = review?.open == true
    var last by remember { mutableStateOf<LineupReview?>(null) }
    if (!visible && last == null) return
    val leave: FiniteAnimationSpec<Float> = motionSpec(tween(Motion.leave, easing = Motion.exit))
    val motion = rememberOverlayMotion(visible, motionSpec(tween(Motion.panel, easing = Motion.standard)),
        motionSpec(tween(Motion.arrive, easing = Motion.standard)), leave)
    if (review == null || !motion.presented) {
        LaunchedEffect(Unit) {
            if (review == null || !controls.opener.requestPlacedFocus()) controls.section.claim()
            last = null
        }
        return
    }
    if (visible) SideEffect { last = review }
    val shown = if (visible) review else last ?: return
    val send = { action: ReviewAction -> if (visible) submit(shown, action) }
    val close = { send(ReviewAction.Close) }
    DrawerPopup(close, dismissOnKeyUp = true) {
        AboveKeyboard {
            val phone = !television && maxWidth < 640.dp
            val scale = if (television) maxWidth / 1920.dp else 1f
            val touch = phone && !LocalPointerHover.current
            var height by remember { mutableFloatStateOf(0f) }
            val drag = rememberSheetDrag(touch, height / 3f, close, leave, motionSpec(tween(Motion.response, easing = Motion.standard)))
            val opacity = when { phone -> .62f; television -> .6f; else -> .55f }
            Box(Modifier.matchParentSize().graphicsLayer { alpha = motion.scrim }.background(Color.Black.copy(alpha = opacity))
                .focusProperties { canFocus = false }.dismissScrim(close))
            val panel = when {
                phone -> Modifier.align(Alignment.BottomCenter).drawerSides().fillMaxWidth().heightIn(max = maxHeight * .8f)
                television -> Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(820.dp * scale)
                else -> Modifier.align(Alignment.CenterEnd).drawerSides().fillMaxHeight().width(460.dp)
            }
            val shape = if (phone) RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp) else RoundedCornerShape(0.dp)
            val inset = when {
                television -> PaddingValues(start = 64.dp * scale, top = 64.dp * scale, end = 96.dp * scale, bottom = 120.dp * scale)
                phone -> PaddingValues(horizontal = 16.dp)
                else -> PaddingValues(24.dp)
            }
            BoxWithConstraints(panel.graphicsLayer {
                if (phone) translationY = size.height * (1f - motion.container) + drag.offset
                else translationX = size.width * (1f - motion.container)
            }.onSizeChanged { height = it.height.toFloat() }.nestedScroll(drag.nestedScroll)
                .clip(shape).background(Palette.surface).semantics { paneTitle = ReviewTitle }
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .padding(bottom = drawerBottomInset()).padding(inset)) {
                val compact = maxHeight < (if (television) 420.dp * scale else 360.dp) * LocalDensity.current.fontScale
                val metrics = remember(television, phone, scale) { ReviewMetrics(television, phone, scale) }
                ReviewContent(shown, metrics, compact, drag.handle, touch, send)
            }
        }
    }
}

internal class ReviewMetrics(val tv: Boolean, val phone: Boolean, val scale: Float) {
    val row = if (tv) (24 * scale).sp else 15.sp
    val heading = if (tv) (27 * scale).sp else 16.sp
    val meta = if (tv) (21 * scale).sp else 13.sp
    val line = if (tv) (29 * scale).sp else 19.sp
    val gap = if (tv) 24.dp * scale else 16.dp
    val radius = if (tv) 16.dp * scale else 12.dp
    val buttonHeight = if (tv) 80.dp * scale else if (phone) 54.dp else 48.dp
}

@Composable
internal fun ReviewTitleRow(metrics: ReviewMetrics, handle: Modifier, touch: Boolean, target: Modifier, close: () -> Unit) {
    val scale = metrics.scale
    Column(Modifier.fillMaxWidth().then(handle)) {
        SheetHandle(touch, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalAlignment = Alignment.CenterVertically) {
            Text(ReviewTitle, Modifier.weight(1f).semantics { heading() },
                fontSize = if (metrics.tv) (34 * scale).sp else 19.sp, fontWeight = FontWeight.Bold)
            if (metrics.tv) TvAction(target.heightIn(min = metrics.buttonHeight), scale, activate = close) { ink ->
                Text("Close", color = ink, fontSize = metrics.row, fontWeight = FontWeight.SemiBold)
            } else AccessibleIconButton(Lucide.X, "Close", close, target, iconSize = 18.dp)
        }
    }
}
