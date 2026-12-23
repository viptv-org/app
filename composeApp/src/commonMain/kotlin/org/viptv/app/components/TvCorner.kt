package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.node.invalidateMeasurementForSubtree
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
    var owner: Any? = null
    var shown = false
}

@Stable
internal class TvCorner {
    internal val entries = mutableStateListOf<TvCornerEntry>()
    internal var focused by mutableStateOf<TvCornerEntry?>(null)
    internal var restore: () -> Unit = {}
    internal var layered = false
    internal var invalidateLayout: () -> Unit = {}

    private fun changed() = invalidateLayout()

    internal fun enter(entry: TvCornerEntry) { if (entry !in entries) { entries += entry; changed() } }

    internal fun leave(entry: TvCornerEntry) {
        if (entries.remove(entry)) changed()
        if (focused === entry) focused = null
        entry.shown = false
    }

    internal fun onFocus(entry: TvCornerEntry, hasFocus: Boolean) {
        if (hasFocus) focused = entry else if (focused === entry) focused = null
    }

    internal fun ordered(): List<TvCornerEntry> = entries.sortedBy { it.place.ordinal }

    internal fun shown(): List<TvCornerEntry> = ordered().filter { it.shown }

    internal fun dialog(): Boolean = entries.any { it.place == TvCornerPlace.Update && it.shown }

    internal fun neighbour(entry: TvCornerEntry, down: Boolean): TvCornerEntry? {
        val cards = shown()
        val index = cards.indexOf(entry)
        return if (index < 0) null else cards.getOrNull(if (down) index + 1 else index - 1)
    }

    internal fun back() {
        val target = focused?.takeIf { it in entries } ?: ordered().firstOrNull { it.place == TvCornerPlace.Update }
        target?.back?.invoke()
    }
}

internal val LocalTvCorner = staticCompositionLocalOf<TvCorner?> { null }

@Composable
internal fun TvCornerCard(place: TvCornerPlace, first: FocusRequester, back: () -> Unit, owner: Any? = null,
    content: @Composable (Float) -> Unit) {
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
    entry.owner = owner
    entry.content = rememberUpdatedState(content)
    if (entry !in corner.entries) corner.enter(entry)
    DisposableEffect(corner, entry) {
        onDispose { corner.leave(entry) }
    }
}

@Composable
internal fun TvCornerHost(corner: TvCorner, owner: Any? = null) {
    ViptvTheme(television = true) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = maxWidth / 1920.dp
            // An update card from another updater is gone before it leaves composition: replacing the updater closes its popup in the same frame.
            corner.entries.filter { it.owner != null && it.owner !== owner }.forEach(corner::leave)
            val entries = corner.ordered()
            val edge = 96.dp * scale
            val gap = 20.dp * scale
            val density = LocalDensity.current
            val focusManager = LocalFocusManager.current
            val space = rememberNoticeSpace()
            val held = remember { mutableStateOf<TvCornerEntry?>(null) }
            val docks = remember { CornerDocks(space) }
            corner.restore = { focusManager.moveFocus(FocusDirection.Down) }
            corner.invalidateLayout = docks::invalidate
            val dialogCard = entries.any { it.place == TvCornerPlace.Update }
            var dialogBefore by remember { mutableStateOf(false) }
            val dialog = entries.isNotEmpty() && (dialogBefore || dialogCard)
            if (dialog) corner.layered = true
            SideEffect { dialogBefore = dialog }
            DisposableEffect(Unit) { onDispose { docks.clear() } }
            LaunchedEffect(entries, corner.focused) {
                val focused = corner.focused
                if (focused != null && focused in entries) { held.value = focused; return@LaunchedEffect }
                val gone = (focused ?: held.value)?.takeIf { it !in entries }
                if (gone == null) { if (focused == null) held.value = null; return@LaunchedEffect }
                held.value = gone
                repeat(8) {
                    withFrameNanos { }
                    val remaining = corner.shown()
                    if (remaining.isNotEmpty()) {
                        if (remaining.first().first.requestFocus()) { held.value = null; return@LaunchedEffect }
                    } else if (corner.entries.isEmpty()) {
                        if (corner.layered) corner.layered = false else corner.restore()
                        held.value = null; return@LaunchedEffect
                    }
                }
            }
            if (entries.isEmpty()) return@BoxWithConstraints
            val edgePx = with(density) { edge.roundToPx() }
            val widthPx = with(density) { (760.dp * scale).roundToPx() }
            val screenWidth = with(density) { maxWidth.roundToPx() }
            val available = with(density) { (maxHeight - edge).toPx().toInt() }.coerceAtLeast(0)
            val stack: @Composable () -> Unit = {
                CornerStack(corner, entries, scale, edge, gap, available, screenWidth, widthPx, edgePx, focusManager, docks)
            }
            if (dialog) {
                InputPopup(alignment = Alignment.TopEnd, onDismissRequest = { corner.back() }) { stack() }
            } else {
                Box(Modifier.align(Alignment.TopEnd).closesOnBack(enabled = corner.focused != null) { corner.back() }) { stack() }
            }
        }
    }
}

@Composable
private fun CornerStack(corner: TvCorner, entries: List<TvCornerEntry>, scale: Float, edge: Dp, gap: Dp, available: Int,
    screenWidth: Int, cardWidth: Int, edgePx: Int, focusManager: FocusManager, docks: CornerDocks) {
    Box(Modifier.padding(top = edge, end = edge)) {
        Layout(
            modifier = Modifier.cornerDocks(docks),
            content = { entries.forEach { entry -> key(entry) { CornerCard(entry, corner, scale, focusManager) } } },
            measurePolicy = { measurables, constraints ->
                val gapPx = gap.roundToPx()
                val limit = minOf(constraints.maxHeight, available)
                val placed = mutableListOf<Pair<Placeable, Int>>()
                val docked = mutableListOf<Triple<Any, NoticeLayer, IntRect>>()
                val live = entries.filter { it in corner.entries }.toSet()
                var next = 0
                var filling = true
                measurables.forEachIndexed { index, measurable ->
                    val entry = entries[index]
                    if (entry !in live) { entry.shown = false; return@forEachIndexed }
                    val card = measurable.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = limit))
                    val fits = filling && next + card.height <= limit
                    entry.shown = fits
                    if (fits) {
                        placed += card to next
                        docked += Triple(entry, if (entry.place == TvCornerPlace.Update) NoticeLayer.Update else NoticeLayer.Crash,
                            IntRect(IntOffset(screenWidth - edgePx - cardWidth, edgePx + next), IntSize(cardWidth, card.height)))
                        next += card.height + gapPx
                    } else filling = false
                }
                docks.cards = docked
                val width = placed.maxOfOrNull { it.first.width } ?: 0
                val height = placed.lastOrNull()?.let { it.second + it.first.height } ?: 0
                layout(width, height) { placed.forEach { (card, top) -> card.place(0, top) } }
            })
    }
}

@Composable
private fun CornerCard(entry: TvCornerEntry, corner: TvCorner, scale: Float, focusManager: FocusManager) {
    Box(Modifier.focusGroup()
        .onFocusChanged { corner.onFocus(entry, it.hasFocus) }
        .onPreviewKeyEvent { event -> handleCornerKey(corner, entry, event, focusManager) }) {
        entry.content?.value?.invoke(scale)
    }
}

private fun handleCornerKey(corner: TvCorner, entry: TvCornerEntry, event: KeyEvent, focusManager: FocusManager): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val down = event.key == Key.DirectionDown
    val up = event.key == Key.DirectionUp
    val vertical = down || up
    val horizontal = event.key == Key.DirectionLeft || event.key == Key.DirectionRight
    if (!vertical && !horizontal) return false
    if (vertical) {
        val next = corner.neighbour(entry, down)
        if (next != null) { next.first.requestFocus(); return true }
        return corner.dialog()
    }
    if (!corner.dialog()) return false
    focusManager.moveFocus(if (event.key == Key.DirectionLeft) FocusDirection.Left else FocusDirection.Right)
    return true
}

private class CornerDocks(private val space: NoticeSpace) {
    var cards: List<Triple<Any, NoticeLayer, IntRect>> = emptyList()
    private val docked = mutableSetOf<Any>()
    private var node: CornerDocksNode? = null

    fun invalidate() { node?.invalidateMeasurementForSubtree() }

    fun place() {
        val keep = cards.map { it.first }.toSet()
        (docked - keep).forEach { space.undock(it) }
        docked.retainAll(keep)
        cards.forEach { (key, layer, bounds) -> space.dock(key, DockEdge.Top, layer, bounds); docked += key }
    }

    fun clear() {
        docked.forEach { space.undock(it) }
        docked.clear()
    }

    fun attach(node: CornerDocksNode) { this.node = node }
    fun detach() { node = null; clear() }
}

private fun Modifier.cornerDocks(docks: CornerDocks): Modifier = this then CornerDocksElement(docks)

private data class CornerDocksElement(val docks: CornerDocks) : ModifierNodeElement<CornerDocksNode>() {
    override fun create() = CornerDocksNode(docks)
    override fun update(node: CornerDocksNode) { node.docks = docks }
}

private class CornerDocksNode(var docks: CornerDocks) : Modifier.Node(), LayoutAwareModifierNode {
    override fun onAttach() = docks.attach(this)
    override fun onPlaced(coordinates: LayoutCoordinates) = docks.place()
    override fun onDetach() = docks.detach()
}
