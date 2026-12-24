@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.ViptvTheme

internal enum class TvCornerPlace { Update, Crash }

internal class TvCornerEntry internal constructor(val place: TvCornerPlace, var first: FocusRequester) {
    var back: () -> Unit = {}
    var content: State<(@Composable (Float) -> Unit)>? = null
}

internal class TvCorner {
    internal val entries = mutableStateListOf<TvCornerEntry>()
    internal var focused by mutableStateOf<TvCornerEntry?>(null)
    internal var lost by mutableStateOf<TvCornerEntry?>(null)
    internal val page = FocusRequester()

    internal fun leave(entry: TvCornerEntry) {
        entries.remove(entry)
        if (focused === entry) {
            focused = null
            lost = entry
        }
    }

    internal fun onFocus(entry: TvCornerEntry, hasFocus: Boolean) {
        if (hasFocus) focused = entry else if (focused === entry) focused = null
    }

    internal fun update(): Boolean = entries.any { it.place == TvCornerPlace.Update }

    internal fun back() {
        val target = focused?.takeIf { it in entries } ?: entries.firstOrNull { it.place == TvCornerPlace.Update }
        target?.back?.invoke()
    }

}

internal val LocalTvCorner = staticCompositionLocalOf<TvCorner?> { null }

@Composable
internal fun TvCornerCard(place: TvCornerPlace, first: FocusRequester, back: () -> Unit, content: @Composable (Float) -> Unit) {
    val corner = LocalTvCorner.current
    if (corner == null) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = maxWidth / 1920.dp
            Box(Modifier.align(Alignment.TopEnd).padding(top = 96.dp * scale, end = 96.dp * scale).closesOnBack(close = back)) {
                content(scale)
            }
        }
        return
    }
    val entry = remember(place) { TvCornerEntry(place, first) }
    entry.first = first
    entry.back = back
    entry.content = rememberUpdatedState(content)
    DisposableEffect(corner, entry) {
        corner.entries += entry
        onDispose { corner.leave(entry) }
    }
}

@Composable
internal fun TvCornerHost(corner: TvCorner) {
    ViptvTheme(television = true) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = maxWidth / 1920.dp
            val edge = 96.dp * scale
            val gap = 20.dp * scale
            val density = LocalDensity.current
            val focusManager = LocalFocusManager.current
            val space = rememberNoticeSpace()
            val docks = remember { CornerDocks(space) }
            val entries = corner.entries.sortedBy { it.place.ordinal }
            val update = entries.any { it.place == TvCornerPlace.Update }
            DisposableEffect(corner) {
                // Restoring a focused child through nested groups needs Compose to save it on every group while a card is up.
                ComposeUiFlags.isFocusRestorationEnabled = true
                onDispose { ComposeUiFlags.isFocusRestorationEnabled = false }
            }
            LaunchedEffect(corner.lost, entries) {
                val lost = corner.lost ?: return@LaunchedEffect
                corner.lost = null
                val next = entries.firstOrNull()
                if (next != null) {
                    next.first.requestFocus()
                } else {
                    // With the flag off restore walks into nested groups instead of focusing the first group directly.
                    val previous = ComposeUiFlags.isFocusRestorationEnabled
                    ComposeUiFlags.isFocusRestorationEnabled = false
                    val restored = corner.page.restoreFocusedChild()
                    ComposeUiFlags.isFocusRestorationEnabled = previous
                    if (!restored) focusManager.moveFocus(FocusDirection.Down)
                }
            }
            if (entries.isEmpty()) return@BoxWithConstraints
            val edgePx = with(density) { edge.roundToPx() }
            val widthPx = with(density) { (760.dp * scale).roundToPx() }
            val screenWidth = with(density) { maxWidth.roundToPx() }
            val available = with(density) { (maxHeight - edge * 2).toPx().toInt() }.coerceAtLeast(0)
            val stack: @Composable () -> Unit = {
                CornerStack(corner, entries, scale, edge, gap, available, screenWidth, widthPx, edgePx, docks)
            }
            if (update) {
                InputPopup(alignment = Alignment.TopEnd, onDismissRequest = { corner.back() }) { stack() }
            } else {
                Box(Modifier.align(Alignment.TopEnd).closesOnBack(enabled = corner.focused != null) { corner.back() }) { stack() }
            }
        }
    }
}

@Composable
private fun CornerStack(corner: TvCorner, entries: List<TvCornerEntry>, scale: Float, edge: Dp, gap: Dp, available: Int,
    screenWidth: Int, cardWidth: Int, edgePx: Int, docks: CornerDocks) {
    Box(Modifier.padding(top = edge, end = edge)) {
        Layout(
            modifier = Modifier.cornerDocks(docks),
            content = { entries.forEach { entry -> key(entry) { CornerCard(entry, corner, scale) } } },
            measurePolicy = { measurables, constraints ->
                val gapPx = gap.roundToPx()
                val limit = minOf(constraints.maxHeight, available)
                val placed = mutableListOf<Pair<Placeable, Int>>()
                val cards = mutableListOf<Pair<TvCornerEntry, IntRect>>()
                var next = 0
                var fitting = true
                measurables.forEachIndexed { index, measurable ->
                    if (!fitting) return@forEachIndexed
                    val card = measurable.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = limit))
                    if (next + card.height > limit) {
                        fitting = false
                        return@forEachIndexed
                    }
                    placed += card to next
                    cards += entries[index] to IntRect(IntOffset(screenWidth - edgePx - cardWidth, edgePx + next), IntSize(cardWidth, card.height))
                    next += card.height + gapPx
                }
                docks.pending = cards
                val width = placed.maxOfOrNull { it.first.width } ?: 0
                val height = placed.lastOrNull()?.let { it.second + it.first.height } ?: 0
                layout(width, height) { placed.forEach { (card, top) -> card.place(0, top) } }
            })
    }
}

@Composable
private fun CornerCard(entry: TvCornerEntry, corner: TvCorner, scale: Float) {
    val focusManager = LocalFocusManager.current
    Box(Modifier.focusGroup()
        .onFocusChanged { corner.onFocus(entry, it.hasFocus) }
        .onPreviewKeyEvent { event -> cornerKey(corner, entry, event, focusManager) }) {
        entry.content?.value?.invoke(scale)
    }
}

private fun cornerKey(corner: TvCorner, entry: TvCornerEntry, event: KeyEvent, focusManager: FocusManager): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    when (event.key) {
        Key.DirectionDown, Key.DirectionUp -> {
            val down = event.key == Key.DirectionDown
            val target = when {
                down && entry.place == TvCornerPlace.Update -> corner.entries.firstOrNull { it.place == TvCornerPlace.Crash }
                !down && entry.place == TvCornerPlace.Crash -> corner.entries.firstOrNull { it.place == TvCornerPlace.Update }
                else -> null
            }
            if (target != null) { target.first.requestFocus(); return true }
            return corner.update()
        }
        Key.DirectionLeft, Key.DirectionRight -> {
            focusManager.moveFocus(if (event.key == Key.DirectionLeft) FocusDirection.Left else FocusDirection.Right)
            return true
        }
        else -> return false
    }
}

private class CornerDocks(private val space: NoticeSpace) {
    var pending: List<Pair<TvCornerEntry, IntRect>> = emptyList()
    private var docked: List<TvCornerEntry> = emptyList()

    fun place() {
        val cards = pending.map { it.first }
        (docked - cards.toSet()).forEach(space::undock)
        pending.forEach { (entry, bounds) ->
            space.dock(entry, DockEdge.Top, if (entry.place == TvCornerPlace.Update) NoticeLayer.Update else NoticeLayer.Crash, bounds)
        }
        docked = cards
    }

    fun clear() {
        docked.forEach(space::undock)
        docked = emptyList()
    }
}

private fun Modifier.cornerDocks(docks: CornerDocks): Modifier = this then CornerDocksElement(docks)

private data class CornerDocksElement(val docks: CornerDocks) : ModifierNodeElement<CornerDocksNode>() {
    override fun create() = CornerDocksNode(docks)
    override fun update(node: CornerDocksNode) { node.docks = docks }
}

private class CornerDocksNode(var docks: CornerDocks) : Modifier.Node(), LayoutAwareModifierNode {
    override fun onPlaced(coordinates: LayoutCoordinates) = docks.place()
    override fun onDetach() = docks.clear()
}
