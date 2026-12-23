package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.InputPopup
import org.viptv.app.components.TvAction
import org.viptv.app.theme.Palette

internal const val TvLicenceListTag = "tv-licence-list"
internal const val TvLicenceTextTag = "tv-licence-text"

@Composable
internal fun TvLicencePanel(works: List<LicenceWork>, notices: LicenceNotices, scale: Float, dismiss: () -> Unit) {
    var open by remember { mutableStateOf<LicenceWork?>(null) }
    var opened by remember { mutableStateOf<String?>(null) }
    val rows = rememberTvDialogStops(works.size)
    val close = rememberTvDialogStop()
    val stops = rows + close
    val textFocus = remember { FocusRequester() }
    val textScroll = rememberScrollState()
    val listScroll = rememberScrollState()
    val rowTops = remember(works) { FloatArray(works.size) }
    val rowHeights = remember(works) { FloatArray(works.size) }
    var listViewport by remember { mutableStateOf(0) }
    var focusedRow by remember { mutableStateOf(0) }
    var viewport by remember { mutableStateOf(0) }
    val step = { (viewport * .8f).coerceAtLeast(1f) }
    fun reveal(index: Int) {
        val top = rowTops.getOrElse(index) { return }
        val bottom = top + rowHeights.getOrElse(index) { 0f }
        val current = listScroll.value.toFloat()
        val target = when {
            top < current -> top
            bottom > current + listViewport -> bottom - listViewport
            else -> return
        }.coerceIn(0f, listScroll.maxValue.toFloat())
        listScroll.dispatchRawDelta(target - current)
    }
    fun walk(step: Int) {
        val next = (focusedRow + step).coerceIn(0, stops.lastIndex)
        if (!stops[next].focus()) return
        focusedRow = next
        if (next < works.size) reveal(next)
    }

    InputPopup(onDismissRequest = { if (open != null) open = null else dismiss() }) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .75f)).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            if (open != null) {
                when (event.key) {
                    Key.DirectionDown -> { textScroll.dispatchRawDelta(step()); true }
                    Key.DirectionUp -> { textScroll.dispatchRawDelta(-step()); true }
                    else -> false
                }
            } else {
                when (event.key) {
                    Key.DirectionUp -> { walk(-1); true }
                    Key.DirectionDown -> { walk(1); true }
                    else -> false
                }
            }
        }, contentAlignment = Alignment.Center) {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(Modifier.width((1184 * scale).dp).heightIn(max = maxHeight * .92f).clip(RoundedCornerShape((24 * scale).dp))
                    .background(Palette.raised).padding(horizontal = (48 * scale).dp)) {
                    Text(open?.name ?: "Open-source licences",
                        Modifier.padding(top = (44 * scale).dp, bottom = (16 * scale).dp),
                        fontSize = (44 * scale).sp, lineHeight = (50 * scale).sp, letterSpacing = (-.88f * scale).sp,
                        fontWeight = FontWeight.Bold)
                    val work = open
                    if (work == null) {
                        Column(Modifier.weight(1f, fill = false).fillMaxWidth().onSizeChanged { listViewport = it.height }
                            .verticalScroll(listScroll).testTag(TvLicenceListTag).padding(top = (8 * scale).dp)) {
                            works.forEachIndexed { index, item ->
                                TvAction(Modifier.tvDialogStop(rows[index]).onGloballyPositioned { coordinates ->
                                    rowTops[index] = coordinates.positionInParent().y
                                    rowHeights[index] = coordinates.size.height.toFloat()
                                }.onFocusChanged { if (it.isFocused) focusedRow = index }.fillMaxWidth().heightIn(min = (96 * scale).dp),
                                    scale, requester = rows[index].requester, ring = false,
                                    contentPadding = PaddingValues(horizontal = (28 * scale).dp), arrangement = Arrangement.Start,
                                    activate = { opened = item.name; open = item }) { ink ->
                                    Column(Modifier.padding(vertical = (12 * scale).dp), verticalArrangement = Arrangement.spacedBy((4 * scale).dp)) {
                                        Text(item.row, color = ink, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp,
                                            fontWeight = FontWeight.SemiBold)
                                        item.sources.forEach { source ->
                                            Text(source, color = ink.copy(alpha = .72f), fontSize = (20 * scale).sp,
                                                lineHeight = (26 * scale).sp)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height((16 * scale).dp))
                        }
                        FlowRow(Modifier.fillMaxWidth().padding(top = (24 * scale).dp, bottom = (44 * scale).dp)) {
                            TvDialogAction(scale, "Close", stop = close, activate = dismiss)
                        }
                    } else {
                        Box(Modifier.fillMaxWidth().weight(1f, fill = false).padding(top = (8 * scale).dp, bottom = (44 * scale).dp)) {
                            Box(Modifier.fillMaxWidth().onSizeChanged { viewport = it.height }.verticalScroll(textScroll)
                                .testTag(TvLicenceTextTag)) {
                                Column(Modifier.fillMaxWidth().focusRequester(textFocus).focusable()) {
                                    when (val notice = notices.of(work)) {
                                        LicenceNotice.Loading -> Text("Reading the packaged notice…", color = Palette.secondary,
                                            fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
                                        LicenceNotice.Unreadable -> Text(LICENCE_UNREADABLE, color = Palette.danger,
                                            fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
                                        is LicenceNotice.Loaded -> Text(notice.text, color = Palette.body,
                                            fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
                                    }
                                    Spacer(Modifier.height((16 * scale).dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        LaunchedEffect(open) {
            if (open != null) {
                repeat(60) {
                    if (runCatching { textFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    withFrameNanos { }
                }
            } else {
                val index = works.indexOfFirst { it.name == opened }
                if (index >= 0) focusedRow = index
                val target = if (index >= 0) rows[index] else rows.firstOrNull() ?: close
                repeat(60) {
                    if (target.focus()) { if (index >= 0) reveal(index); return@LaunchedEffect }
                    withFrameNanos { }
                }
            }
        }
    }
}
