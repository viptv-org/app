package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

private const val TextPanelScroll = .8f

@Composable
internal fun TvTextPanel(title: String, meta: String?, text: String, scale: Float, dismiss: () -> Unit) {
    val scroll = rememberScrollState()
    val body = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    var reading by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val scrolls = scroll.maxValue in 1 until Int.MAX_VALUE
    val shape = RoundedCornerShape(22.dp * scale)
    LaunchedEffect(Unit) {
        withFrameTimeoutOrNull(1500) {
            while (scroll.maxValue == Int.MAX_VALUE || !(if (scroll.maxValue > 0) body else close).requestPlacedFocus()) withFrameNanos { }
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Palette.background.copy(alpha = .94f))
            .dismissScrim(remember { MutableInteractionSource() }, dismiss))
        Column(Modifier.fillMaxSize().padding(horizontal = 192.dp * scale, vertical = 54.dp * scale)
            .semantics { paneTitle = title }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .closesOnBack(close = dismiss)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        if (reading && scroll.canScrollForward) scroll.dispatchRawDelta(scroll.viewportSize * TextPanelScroll)
                        else close.requestPlacedFocus()
                        true
                    }
                    Key.DirectionUp -> {
                        if (reading) scroll.dispatchRawDelta(-scroll.viewportSize * TextPanelScroll)
                        else if (scrolls) body.requestPlacedFocus()
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> true
                    else -> false
                }
            }, verticalArrangement = Arrangement.spacedBy(22.dp * scale)) {
            Text(title, Modifier.padding(top = 30.dp * scale).semantics { heading() }, fontSize = (56 * scale).sp,
                lineHeight = (68 * scale).sp, letterSpacing = (-1.12f * scale).sp, fontWeight = FontWeight.Bold)
            meta?.let { Text(it, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp) }
            Box(Modifier.weight(1f).fillMaxWidth().focusRequester(body).onFocusLook { focused = it }
                .onFocusChanged { reading = it.isFocused }.tvFocusOutline(focused, 22.dp * scale, scale).getsFocusBack().focusable(scrolls)
                .semantics(mergeDescendants = true) { }
                .clip(shape).background(Palette.surface)
                .drawWithContent {
                    drawContent()
                    if (!scrolls) return@drawWithContent
                    val inset = 30.dp.toPx() * scale
                    val width = 6.dp.toPx() * scale
                    val track = size.height - inset * 2
                    val thumb = (track * scroll.viewportSize / (scroll.viewportSize + scroll.maxValue)).coerceAtLeast(48.dp.toPx() * scale)
                    drawRoundRect(Color.White.copy(alpha = .35f), Offset(size.width - 18.dp.toPx() * scale - width,
                        inset + (track - thumb) * scroll.value / scroll.maxValue), Size(width, thumb), CornerRadius(width / 2))
                }
                .verticalScroll(scroll).padding(start = 34.dp * scale, top = 30.dp * scale, end = 60.dp * scale, bottom = 30.dp * scale)) {
                Text(text, color = Palette.body, fontSize = (28 * scale).sp, lineHeight = (42 * scale).sp)
            }
            TvAction(Modifier.heightIn(min = 72.dp * scale), scale, requester = close, contentPadding = PaddingValues(horizontal = 34.dp * scale),
                activate = dismiss) { ink ->
                Text("Close", color = ink, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(end = 96.dp * scale, bottom = 54.dp * scale).clearAndSetSemantics { },
            horizontalArrangement = Arrangement.spacedBy(36.dp * scale), verticalAlignment = Alignment.CenterVertically) {
            if (scrolls) TvKeyHint("▲ ▼", "Scroll", scale)
            TvKeyHint("BACK", "Close", scale)
        }
    }
}

@Composable
private fun TvKeyHint(key: String, action: String, scale: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.widthIn(min = 40.dp * scale).heightIn(min = 34.dp * scale)
            .border(2.dp * scale, Color.White.copy(alpha = .28f), RoundedCornerShape(10.dp * scale))
            .padding(horizontal = 10.dp * scale, vertical = 6.dp * scale), contentAlignment = Alignment.Center) {
            Text(key, fontSize = (16 * scale).sp, lineHeight = (20 * scale).sp, fontWeight = FontWeight.Bold)
        }
        Text(action, color = Palette.secondary, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp)
    }
}
