package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.LiveRed
import org.viptv.app.components.frameDelay
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.readsInFull
import com.composables.icons.lucide.Layers
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Play
import com.composables.icons.lucide.Star
import com.composables.icons.lucide.X
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.LocalMenuMetrics
import org.viptv.app.components.MenuFailure
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.PopoverMenu
import org.viptv.app.components.PopoverMenuDivider
import org.viptv.app.components.PopoverMenuItem
import org.viptv.app.components.claim
import org.viptv.app.components.getsFocusBack
import org.viptv.app.components.tvHold
import org.viptv.app.components.pageRow
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.theme.Palette

@Stable
internal class TvLiveGridState {
    var key by mutableStateOf<String?>(null)
    var preferred: String? = null
    var focus by mutableStateOf(LiveGridFocus())
    var top by mutableStateOf(0)
    var visible by mutableStateOf(1)
    var focused by mutableStateOf(false)
    var fullGuide by mutableStateOf(false)

    fun row(rows: List<LiveChannel>) = rows.indexOfFirst { it.key() == key }.takeIf { it >= 0 }
        ?: rows.indexOfFirst { it.key() == preferred }.takeIf { it >= 0 } ?: 0
    fun firstRow(rows: List<LiveChannel>, visible: Int = this.visible) = liveGridTop(top.coerceIn(0, maxOf(0, rows.size - visible)), row(rows), visible)
}

@Composable
internal fun rememberTvLiveGrid(startOver: Boolean): TvLiveGridState {
    val origin = LocalLiveClock.current?.originMillis ?: 0L
    return rememberSaveable(saver = tvLiveGridSaver(origin, startOver)) { TvLiveGridState() }
}

// Guide minutes count from the clock's origin, which moves every half hour, also while the page is away.
private fun tvLiveGridSaver(origin: Long, startOver: Boolean) = listSaver<TvLiveGridState, Any>(
    save = { listOf(it.top, it.focus.minute, it.focus.window, it.focus.channel, it.fullGuide, origin) },
    restore = { saved ->
        val passed = ((origin - saved[5] as Long) / 60_000).toInt()
        if (startOver) null else TvLiveGridState().apply {
            top = saved[0] as Int
            focus = LiveGridFocus(minute = (saved[1] as Int - passed).coerceAtLeast(0), window = (saved[2] as Int - passed).coerceAtLeast(0),
                channel = saved[3] as Boolean)
            fullGuide = saved[4] as Boolean
        }
    },
)

internal data class TvLiveGridTarget(val channel: LiveChannel, val block: LiveGridBlock?)

internal fun TvLiveGridState.target(rows: List<LiveChannel>, limit: Int): TvLiveGridTarget? {
    val channel = rows.getOrNull(row(rows)) ?: return null
    if (focus.channel) return TvLiveGridTarget(channel, null)
    return TvLiveGridTarget(channel, focus.cell(liveGridBlocks(channel.programs, 0, limit))?.block)
}

internal fun liveGridOnNow(block: LiveGridBlock, now: Int) = now in block.begin until block.end

internal val TvGuideOk = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

private data class TvGuideOkTarget(val button: Key, val channelKey: String, val focus: LiveGridFocus) {
    fun matches(channelKey: String, focus: LiveGridFocus) = this.channelKey == channelKey && this.focus == focus
}

@Composable
internal fun TvGuideTile(playing: LiveChannel, requester: FocusRequester, resume: () -> Unit, video: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier = Modifier, short: Boolean = false) {
    val shape = RoundedCornerShape(12.dp)
    var focused by remember { mutableStateOf(false) }
    Box(modifier.focusRequester(requester).onFocusLook { focused = it }.background(if (video == null) Color.Black else Color.Transparent)
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = resume, shape = shape)
        .onPreviewKeyEvent { event -> if (event.key in TvGuideOk) { if (event.type == KeyEventType.KeyDown) resume(); true } else false }
        .getsFocusBack().focusable()) {
        video?.invoke(Modifier.fillMaxSize())
        val type = LocalLiveGuideType.current
        val tv = type == LiveGuideType.Tv
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .7f))))
            .padding(if (tv) 10.dp else 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(7.dp).background(TvGuidePlaying, CircleShape))
            Text(if (short) "Playing" else listOfNotNull("Playing ·", playing.number, playing.name).joinToString(" "), Modifier.readsInFull(focused), fontSize = type.ruler, lineHeight = type.rulerLine,
                fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = if (tv) 1 else 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TvGuideGrid(rows: List<LiveChannel>, state: TvLiveGridState, now: Int, playing: String?, requester: FocusRequester,
    up: FocusRequester?, watch: (LiveChannel) -> Unit, resume: () -> Unit, later: (LiveChannel) -> Unit, favourite: ((LiveChannel) -> Unit)?,
    guidesWanted: (List<LiveChannel>) -> Unit, more: (() -> Unit)?, busy: Boolean, pageError: String? = null, modifier: Modifier = Modifier,
    chooseSources: ((LiveChannel) -> Unit)? = null) {
    val limit = remember(rows) { liveGridLimit(rows.map { it.programs }) }
    val row = state.row(rows)
    val top = state.firstRow(rows)
    var menuChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var wasMenuOpen by remember { mutableStateOf(false) }
    var okTarget by remember { mutableStateOf<TvGuideOkTarget?>(null) }
    fun matchingChannel(target: TvGuideOkTarget): LiveChannel? = rows.getOrNull(state.row(rows))
        ?.takeIf { state.focused && target.matches(it.key(), state.focus) }
    fun takeOkChannel(button: Key? = null): LiveChannel? {
        val target = okTarget ?: return null
        okTarget = null
        return if (button == null || target.button == button) matchingChannel(target) else null
    }
    SideEffect { if (okTarget?.let(::matchingChannel) == null) okTarget = null }
    LaunchedEffect(menuChannel) {
        if (menuChannel != null) wasMenuOpen = true
        else if (wasMenuOpen) {
            wasMenuOpen = false
            requester.claim()
        }
    }
    val rowKeys = remember(rows) { rows.map(LiveChannel::key) }
    val currentRows by rememberUpdatedState(rows)
    LaunchedEffect(top, rowKeys) {
        if (rowKeys.isEmpty()) return@LaunchedEffect
        frameDelay(60)
        guidesWanted(currentRows.subList(maxOf(0, top - state.visible), minOf(currentRows.size, top + 3 * state.visible)))
    }
    LaunchedEffect(top, rows.size, busy) { if (!busy && pageError == null && more != null && top + 2 * state.visible >= rows.size) more() }
    fun activate(channel: LiveChannel, block: LiveGridBlock?) {
        when {
            block != null && !liveGridOnNow(block, now) -> later(channel)
            channel.id == playing -> resume()
            else -> watch(channel)
        }
    }
    fun moveTo(index: Int, focus: LiveGridFocus) {
        val target = index.coerceIn(0, rows.lastIndex)
        val key = rows[target].key()
        if (okTarget?.matches(key, focus) == false) okTarget = null
        state.key = key; state.focus = focus
        state.top = liveGridTop(top, target, state.visible)
    }
    // OK activates on release so tvHold can intercept a long press without tuning the channel first.
    fun handle(event: KeyEvent): Boolean {
        if (rows.isEmpty() || menuChannel != null) return false
        val key = event.key
        if (key in TvGuideOk) {
            if (event.type == KeyEventType.KeyDown) {
                okTarget = rows.getOrNull(state.row(rows))?.let { TvGuideOkTarget(key, it.key(), state.focus) }
                return true
            }
            if (event.type == KeyEventType.KeyUp) takeOkChannel(key)?.let { channel ->
                val blocks = liveGridBlocks(channel.programs, 0, limit)
                val focus = state.focus
                activate(channel, if (focus.channel) null else focus.cell(blocks)?.block)
            }
            return true
        }
        if (event.type != KeyEventType.KeyDown) return false
        val blocks = liveGridBlocks(rows[row].programs, 0, limit)
        val focus = state.focus
        when (key) {
            Key.DirectionUp -> if (row == 0) return up?.let { it.requestFocus(); true } ?: false else moveTo(row - 1, focus)
            Key.DirectionDown -> if (row < rows.lastIndex) moveTo(row + 1, focus) else return false
            Key.DirectionRight -> moveTo(row, focus.right(blocks, limit))
            Key.DirectionLeft -> if (focus.channel) return false else moveTo(row, focus.left(blocks))
            Key.ChannelUp, Key.PageUp -> moveTo(row - state.visible, focus)
            Key.ChannelDown, Key.PageDown -> moveTo(row + state.visible, focus)
            Key.Menu, Key.Bookmark -> favourite?.invoke(rows[row]) ?: return false
            else -> return false
        }
        return true
    }
    BoxWithConstraints(modifier.clipToBounds().semantics {
        verticalScrollAxisRange = ScrollAxisRange({ top.toFloat() }, { maxOf(0, rows.size - state.visible).toFloat() })
    }) {
        val gap = LiveGuideColumnGap
        val metrics = liveGuideMetrics
        val channelWidth = metrics.channelWidth
        val unit = (maxWidth - channelWidth - gap) / LiveGridSpan
        val header = liveGuideHeaderHeight()
        val fits = ((maxHeight - header + LiveGuideRowGap) / (metrics.rowHeight + LiveGuideRowGap)).toInt().coerceAtLeast(1)
        SideEffect { state.visible = fits }
        val first = state.firstRow(rows, fits)
        val window = state.focus.window
        val focusedTarget = state.target(rows, limit)
        val numberWidth = tvGuideNumberWidth(rows)
        val keyboardFocus = isKeyboardFocusVisible()
        val lit = state.focused && keyboardFocus
        Column(Modifier.focusRequester(requester).onFocusChanged { state.focused = it.isFocused; if (!it.isFocused) okTarget = null }
            .tvHold(enabled = rows.isNotEmpty() && menuChannel == null) { menuChannel = takeOkChannel() }
            .onPreviewKeyEvent(::handle).getsFocusBack().focusable()
            .semantics { onClick { if (rows.isEmpty()) false else { activate(rows[row], if (state.focus.channel) null else state.focus.cell(liveGridBlocks(rows[row].programs, 0, limit))?.block); true } }
                contentDescription = focusedTarget?.let { target -> listOfNotNull(target.channel.number, target.channel.name,
                (target.block as? LiveGridProgramme)?.program?.title ?: if (target.block != null) "Live" else null).joinToString(", ") } ?: "Guide" }) {
            LiveGuideHeader(window, unit, channelWidth, Modifier.height(header))
            Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) {
                Column(verticalArrangement = Arrangement.spacedBy(LiveGuideRowGap)) {
                    rows.subList(first, minOf(rows.size, first + fits + 1)).forEachIndexed { offset, channel ->
                        val index = first + offset
                        key(channel.key()) {
                            val focusedRow = index == row
                            val onChannel = focusedRow && state.focus.channel
                            val blocks = liveGridBlocks(channel.programs, 0, limit)
                            val focusedBlock = if (focusedRow && !state.focus.channel) state.focus.cell(blocks)?.block else null
                            Box {
                                Row(Modifier.pageRow().height(metrics.rowHeight)) {
                                    LiveGuideChannelCell(channel, when { onChannel && lit -> LiveGuideMark.Lit; focusedRow -> LiveGuideMark.Ringed; else -> LiveGuideMark.None },
                                        playing = channel.id == playing, numberWidth = numberWidth, onClick = {
                                            moveTo(index, state.focus.copy(channel = true)); requester.requestFocus(); activate(channel, null)
                                        })
                                    Spacer(Modifier.width(gap))
                                    TvGuideRowBlocks(channel, blocks, window, now, unit, focusedBlock) { block ->
                                        moveTo(index, state.focus.copy(channel = false, minute = maxOf(block.begin, window))); requester.requestFocus(); activate(channel, block)
                                    }
                                }
                                TvLiveChannelMenu(
                                    channel = channel,
                                    expanded = menuChannel?.key() == channel.key(),
                                    playing = channel.id == playing,
                                    onDismiss = { menuChannel = null },
                                    onWatch = { if (channel.id == playing) resume() else watch(channel) },
                                    onFavourite = favourite?.let { toggle -> { toggle(channel) } },
                                    onSources = chooseSources?.takeIf { (channel.sourceCount ?: 0L) > 1L }?.let { pick -> { pick(channel) } },
                                )
                            }
                        }
                    }
                    if (first + fits >= rows.size) {
                        val footer = Modifier.fillMaxWidth()
                        when {
                            busy -> ListEndFooter(loading = true, noun = "channels", modifier = footer, television = true, scale = LocalTvScale.current)
                            pageError != null -> ListEndFooter(failed = true, retry = more, noun = "channels", modifier = footer, television = true, scale = LocalTvScale.current)
                            more == null -> ListEndFooter(ended = true, noun = "channels", modifier = footer, television = true, scale = LocalTvScale.current)
                        }
                    }
                }
                if (now in window until window + LiveGridSpan) Box(Modifier.matchParentSize().padding(start = channelWidth + gap + unit * (now - window))) {
                    Box(Modifier.width(2.dp).fillMaxHeight().background(LiveRed))
                }
            }
        }
    }
}

@Composable
private fun TvLiveChannelMenu(
    channel: LiveChannel,
    expanded: Boolean,
    playing: Boolean,
    onDismiss: () -> Unit,
    onWatch: () -> Unit,
    onFavourite: (() -> Unit)?,
    onSources: (() -> Unit)?,
) {
    val first = remember { FocusRequester() }
    val star = remember { FocusRequester() }
    val target = liveFavoriteTarget(channel.id)
    val pending = LocalPendingMutation.current.isPending(target)
    PopoverMenu(expanded, onDismiss, paneTitle = "Channel actions", scale = LocalTvScale.current, television = true) {
        PopoverMenuItem(if (playing) "Resume" else "Watch", Lucide.Play, requester = first, onClick = { onDismiss(); onWatch() })
        if (onFavourite != null || onSources != null) PopoverMenuDivider()
        onFavourite?.let { toggle ->
            Box(Modifier.focusRequester(star)) {
                PopoverMenuItem(if (pending) "Saving…" else favouriteActionLabel(channel.favorite), Lucide.Star,
                    onClick = { onDismiss(); if (!pending) toggle() })
            }
            MenuFailure(target, star, Modifier.padding(horizontal = LocalMenuMetrics.current.outerPadding))
        }
        onSources?.let { pick ->
            PopoverMenuItem("Sources (${channel.sourceCount})", Lucide.Layers, onClick = { onDismiss(); pick() })
        }
        PopoverMenuDivider()
        PopoverMenuItem("Cancel", Lucide.X, onClick = onDismiss)
    }
}

@Composable
private fun tvGuideNumberWidth(rows: List<LiveChannel>): Dp {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    val numbers = rows.mapNotNull { it.number }.distinct()
    val size = LocalLiveGuideType.current.number
    val floor = liveGuideMetrics.numberWidth
    val base = LocalTextStyle.current
    val style = liveGuideNumberStyle(base, LocalLiveGuideType.current)
    return remember(measurer, density, numbers, size, floor, base) {
        val widest = numbers.maxOfOrNull { measurer.measure(it, style, softWrap = false).size.width } ?: 0
        maxOf(floor, with(density) { widest.toDp() } + 1.dp)
    }
}

@Composable
private fun TvGuideRowBlocks(channel: LiveChannel, blocks: List<LiveGridBlock>, window: Int, now: Int, unit: Dp,
    focused: LiveGridBlock?, click: (LiveGridBlock) -> Unit) {
    Box(Modifier.fillMaxWidth().fillMaxHeight()) {
        liveGridCells(blocks, window).forEach { cell ->
            val mark = if (cell.block == focused) LiveGuideMark.Ringed else LiveGuideMark.None
            val programme = (cell.block as? LiveGridProgramme)?.program
            val place = Modifier.offset(x = unit * (cell.begin - window)).width((unit * (cell.end - cell.begin) - 4.dp).coerceAtLeast(1.dp)).fillMaxHeight()
            if (programme == null) LiveGuideLiveBlock(channel, mark, place) { click(cell.block) }
            else LiveGuideProgrammeBlock(programme, mark, liveGridOnNow(cell.block, now), place, clipped = programme.start < window) { click(cell.block) }
        }
    }
}
