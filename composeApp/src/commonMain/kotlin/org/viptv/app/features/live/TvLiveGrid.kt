package org.viptv.app.features.live

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.frameDelay
import androidx.compose.ui.platform.LocalDensity

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Layers
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Play
import com.composables.icons.lucide.Star
import com.composables.icons.lucide.X
import org.jetbrains.compose.resources.Font
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.LiveRed
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.PopoverMenu
import org.viptv.app.components.PopoverMenuDivider
import org.viptv.app.components.PopoverMenuItem
import org.viptv.app.components.TvAction
import org.viptv.app.components.claim
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.tvHold
import org.viptv.app.format.providerText
import org.viptv.app.resources.Res
import org.viptv.app.resources.bricolage
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.theme.Palette

internal val TvGuidePlaying = Color(0xFF9AC7FF)
private val TvGuideTile = Color(0xFF26262A)
private val TvGuideMuted = Color(0xFF4A4945)
private val TvGuideRowHeight = 72.dp
private val TvGuideGap = 6.dp
private val TvGuideChannelWidth = 380.dp
private val TvGuideRulerHeight = 40.dp

@Stable
internal class TvLiveGridState {
    var key by mutableStateOf<String?>(null)
    var preferred: String? = null
    var focus by mutableStateOf(LiveGridFocus())
    var top by mutableStateOf(0)
    var visible by mutableStateOf(1)
    var focused by mutableStateOf(false)
    var expanded by mutableStateOf(false)

    fun row(rows: List<LiveChannel>) = rows.indexOfFirst { it.key() == key }.takeIf { it >= 0 }
        ?: rows.indexOfFirst { it.key() == preferred }.takeIf { it >= 0 } ?: 0
    fun firstRow(rows: List<LiveChannel>) = liveGridTop(top.coerceIn(0, maxOf(0, rows.size - visible)), row(rows), visible)
}

internal data class TvLiveGridTarget(val channel: LiveChannel, val block: LiveGridBlock?)

internal fun TvLiveGridState.target(rows: List<LiveChannel>, limit: Int): TvLiveGridTarget? {
    val channel = rows.getOrNull(row(rows)) ?: return null
    if (focus.channel) return TvLiveGridTarget(channel, null)
    return TvLiveGridTarget(channel, focus.cell(liveGridBlocks(channel.programs, 0, limit))?.block)
}

internal fun liveGridOnNow(block: LiveGridBlock, now: Int) = now in block.begin until block.end

private val displayFamily @Composable get() = FontFamily(Font(Res.font.bricolage, FontWeight.ExtraBold))

@Composable
internal fun TvGuideLogo(channel: LiveChannel, width: Dp, height: Dp, radius: Dp, padding: Dp, monogram: Float, scale: Float, fill: Color = TvGuideTile) {
    Box(Modifier.size(width, height).clip(RoundedCornerShape(radius)).background(fill), contentAlignment = Alignment.Center) {
        val art = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
        if (art != null) AsyncImage(art, null, Modifier.fillMaxSize().padding(padding), contentScale = ContentScale.Fit)
        else Text(liveChannelMonogram(channel.card.title) ?: "TV", fontSize = (monogram * scale).sp, lineHeight = (monogram * 1.2f * scale).sp,
            fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1)
    }
}

@Composable
private fun TvGuideFlag(flag: String, scale: Float, text: Float = 11f) {
    Row(Modifier.border(1.dp * scale, Palette.surface3, RoundedCornerShape(5.dp * scale))
        .background(Palette.background.copy(alpha = .72f), RoundedCornerShape(5.dp * scale)).padding(horizontal = 6.dp * scale, vertical = 1.dp * scale),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp * scale)) {
        if (flag == "LIVE") Box(Modifier.size(6.dp * scale).background(LiveRed, CircleShape))
        Text(flag, fontSize = (text * scale).sp, lineHeight = (text * 1.3f * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text, letterSpacing = (.4f * scale).sp)
    }
}

@Composable
private fun TvGuideLiveLabel(channel: LiveChannel, size: Float, scale: Float, dark: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
        val slot = channel.emptySlot
        if (!slot) {
            Box(Modifier.size((size * .42f).dp * scale).background(LiveRed, CircleShape))
            Text("Live", fontSize = (size * scale).sp, lineHeight = (size * 1.25f * scale).sp, fontWeight = FontWeight.Bold,
                color = if (dark) Palette.background else Palette.text, maxLines = 1)
            channel.category?.let { Text("·", fontSize = (size * scale).sp, color = if (dark) TvGuideMuted else Palette.tertiary) }
        }
        val detail = if (slot) LiveNothingScheduled else channel.category
        detail?.let { Text(it, fontSize = (size * scale).sp, lineHeight = (size * 1.25f * scale).sp, color = if (dark) TvGuideMuted else Palette.secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
internal fun TvGuidePanel(target: TvLiveGridTarget?, now: Int, scale: Float, expanded: Boolean, modifier: Modifier = Modifier,
    modeSummary: LiveModeSummary? = null) {
    val channel = target?.channel ?: return
    val programme = (target.block as? LiveGridProgramme)?.program
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            channel.number?.let { Text(it, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, color = Palette.secondary, fontWeight = FontWeight.SemiBold) }
            TvGuideLogo(channel, 54.dp * scale, 36.dp * scale, 6.dp * scale, 4.dp * scale, 12f, scale)
            Text(channel.name, Modifier.weight(1f, fill = false), fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.SemiBold, color = Palette.body,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            TvChannelMetaBadges(channel, scale)
            modeSummary?.subtitle?.let { label ->
                TvGuideMetaPill(label, scale, fill = Palette.surface, ink = Palette.secondary)
            }
        }
        val title = programme?.title ?: if (channel.emptySlot) LiveNothingScheduled else "Live"
        Text(title, fontSize = (44 * scale).sp, lineHeight = (51 * scale).sp, fontFamily = displayFamily, fontWeight = FontWeight.ExtraBold,
            color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (programme == null) channel.category?.let { Text(it, fontSize = (19 * scale).sp, lineHeight = (27 * scale).sp, color = Palette.body,
            maxLines = 1, overflow = TextOverflow.Ellipsis) }
        else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                programme.flag?.let { TvGuideFlag(it, scale, 15f) }
                val status = when {
                    now in programme.start until programme.end -> "${programme.end - now} min left"
                    now < programme.start -> "Starts in ${programme.start - now} min"
                    else -> null
                }
                Text(listOfNotNull("${liveTime(programme.start)} – ${liveTime(programme.end)}", status).joinToString("  ·  "),
                    fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, color = Palette.secondary, maxLines = 1)
            }
            Column {
                channel.category?.let { Text(it, fontSize = (19 * scale).sp, lineHeight = (27 * scale).sp, color = Palette.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                programme.description.providerText()?.let { Text(it, fontSize = (19 * scale).sp, lineHeight = (27 * scale).sp, color = Palette.body,
                    maxLines = if (expanded) 4 else 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
internal fun TvGuidePreview(playing: LiveChannel?, focused: LiveChannel?, scale: Float, requester: FocusRequester, down: FocusRequester?,
    resume: () -> Unit, video: (@Composable (Modifier) -> Unit)?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp * scale)
    if (playing == null) {
        Box(modifier.size(480.dp * scale, 270.dp * scale).clip(shape).background(Palette.surface), contentAlignment = Alignment.Center) {
            focused?.let { TvGuideLogo(it, 220.dp * scale, 140.dp * scale, 14.dp * scale, 18.dp * scale, 40f, scale, Palette.surface) }
        }
        return
    }
    var lit by remember { mutableStateOf(false) }
    Box(modifier.size(480.dp * scale, 270.dp * scale).focusRequester(requester).focusProperties { if (down != null) this.down = down }
        .onFocusChanged { lit = it.isFocused }.clip(shape).background(if (video == null) Color.Black else Color.Transparent)
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = resume, shape = shape)
        .onPreviewKeyEvent { event -> if (event.key in TvGuideOk) { if (event.type == KeyEventType.KeyDown) resume(); true } else false }
        .focusable()) {
        video?.invoke(Modifier.fillMaxSize())
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .7f))))
            .padding(14.dp * scale), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
            Box(Modifier.size(9.dp * scale).background(TvGuidePlaying, CircleShape))
            Text(listOfNotNull("Playing ·", playing.number, playing.name).joinToString(" "), fontSize = (17 * scale).sp, lineHeight = (22 * scale).sp,
                fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (lit) Box(Modifier.matchParentSize().border(3.dp * scale, Palette.text, shape))
    }
}

internal data class TvGuideChip(val key: String, val label: String, val selected: Boolean, val choose: () -> Unit)

@Composable
internal fun TvGuideChips(chips: List<TvGuideChip>, scale: Float, entry: FocusRequester, down: FocusRequester?, up: FocusRequester?, modifier: Modifier = Modifier) {
    val state = rememberPageListState()
    val selected = chips.indexOfFirst { it.selected }.coerceAtLeast(0)
    var rowFocused by remember { mutableStateOf(false) }
    LaunchedEffect(selected, rowFocused, chips.size) {
        if (!rowFocused && selected < chips.size && state.layoutInfo.visibleItemsInfo.none { it.index == selected }) state.scrollToItem(selected)
    }
    androidx.compose.foundation.lazy.LazyRow(modifier.onFocusChanged { rowFocused = it.hasFocus }, state = state, horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
        items(chips.size, key = { chips[it].key }) { index ->
            val chip = chips[index]
            TvAction(Modifier.heightIn(min = 44.dp * scale).focusProperties { if (down != null) this.down = down; if (up != null) this.up = up },
                scale, requester = if (index == selected) entry else null, activate = chip.choose, selected = chip.selected,
                background = if (chip.selected) Palette.body else Palette.surface, cornerRadius = 22.dp * scale, ring = false,
                contentPadding = PaddingValues(horizontal = 18.dp * scale)) { ink ->
                Text(chip.label, fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                    color = if (chip.selected && ink == Palette.text) Palette.background else ink)
            }
        }
    }
}

internal val TvGuideOk = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

@Composable
internal fun TvGuideGrid(rows: List<LiveChannel>, state: TvLiveGridState, now: Int, scale: Float, playing: String?, requester: FocusRequester,
    up: FocusRequester?, watch: (LiveChannel) -> Unit, resume: () -> Unit, favourite: ((LiveChannel) -> Unit)?,
    guidesWanted: (List<LiveChannel>) -> Unit, more: (() -> Unit)?, busy: Boolean, pageError: String? = null, modifier: Modifier = Modifier,
    chooseSources: ((LiveChannel) -> Unit)? = null) {
    val limit = remember(rows) { liveGridLimit(rows.map { it.programs }) }
    val row = state.row(rows)
    val top = state.firstRow(rows)
    var menuChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var wasMenuOpen by remember { mutableStateOf(false) }
    var okPressed by remember { mutableStateOf(false) }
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
            block == null -> watch(channel)
            !liveGridOnNow(block, now) -> state.expanded = !state.expanded
            channel.id == playing -> resume()
            else -> watch(channel)
        }
    }
    fun moveTo(index: Int, focus: LiveGridFocus) {
        val target = index.coerceIn(0, rows.lastIndex)
        state.key = rows[target].key(); state.focus = focus; state.expanded = false
        state.top = liveGridTop(top, target, state.visible)
    }
    // OK activates on release so tvHold can intercept a long press without tuning the channel first.
    fun handle(event: KeyEvent): Boolean {
        if (rows.isEmpty() || menuChannel != null) return false
        val key = event.key
        if (key in TvGuideOk) {
            if (event.type == KeyEventType.KeyDown) {
                okPressed = true
                return true
            }
            val fire = okPressed
            okPressed = false
            if (fire && event.type == KeyEventType.KeyUp) {
                val blocks = liveGridBlocks(rows[row].programs, 0, limit)
                val focus = state.focus
                activate(rows[row], if (focus.channel) null else focus.cell(blocks)?.block)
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
        val gap = TvGuideGap * scale
        val channelWidth = TvGuideChannelWidth * scale
        val gridWidth = maxWidth - channelWidth - gap
        val unit = gridWidth / LiveGridSpan
        val rowHeight = TvGuideRowHeight * scale
        val ruler = maxOf(TvGuideRulerHeight * scale, with(LocalDensity.current) { (26 * scale).sp.toDp() })
        val fits = ((maxHeight - ruler + gap) / (rowHeight + gap)).toInt().coerceAtLeast(1)
        SideEffect { state.visible = fits }
        val window = state.focus.window
        val nowX = unit * (now - window)
        val focusedTarget = state.target(rows, limit)
        val numberWidth = tvGuideNumberWidth(rows, scale)
        Column(Modifier.focusRequester(requester).onFocusChanged { state.focused = it.isFocused; if (!it.isFocused) okPressed = false }
            .tvHold(enabled = rows.isNotEmpty() && menuChannel == null) {
                okPressed = false
                rows.getOrNull(state.row(rows))?.let { menuChannel = it }
            }
            .onPreviewKeyEvent(::handle).focusable()
            .semantics { onClick { if (rows.isEmpty()) false else { activate(rows[row], if (state.focus.channel) null else state.focus.cell(liveGridBlocks(rows[row].programs, 0, limit))?.block); true } }
                contentDescription = focusedTarget?.let { target -> listOfNotNull(target.channel.number, target.channel.name,
                (target.block as? LiveGridProgramme)?.program?.title ?: if (target.block != null) "Live" else null).joinToString(", ") } ?: "Guide" }) {
            Row(Modifier.height(ruler), verticalAlignment = Alignment.CenterVertically) {
                Text("Today", Modifier.width(channelWidth + gap).padding(start = 16.dp * scale), fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp,
                    fontWeight = FontWeight.Bold, color = Palette.text)
                Box(Modifier.width(gridWidth).fillMaxHeight()) {
                    for (step in 0 until LiveGridSpan / LiveGridStep) Text(liveTime(window + step * LiveGridStep), Modifier.offset(x = unit * (step * LiveGridStep))
                        .padding(start = 12.dp * scale).align(Alignment.CenterStart), fontSize = (17 * scale).sp, lineHeight = (21 * scale).sp, color = Palette.secondary)
                    if (now in window until window + LiveGridSpan) Text(liveTime(now), Modifier.offset(x = nowX - 30.dp * scale).width(60.dp * scale)
                        .align(Alignment.CenterStart).background(LiveRed, RoundedCornerShape(6.dp * scale)).padding(vertical = 2.dp * scale),
                        fontSize = (15 * scale).sp, lineHeight = (19 * scale).sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center)
                }
            }
            Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) {
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    rows.subList(top, minOf(rows.size, top + fits + 1)).forEachIndexed { offset, channel ->
                        val index = top + offset
                        key(channel.key()) {
                            val focusedRow = index == row
                            Box {
                                Row(Modifier.height(rowHeight)) {
                                    TvGuideChannelCell(channel, scale, channelWidth, numberWidth, focusedRow, focusedRow && state.focused && state.focus.channel, channel.id == playing) {
                                        moveTo(index, state.focus.copy(channel = true)); requester.requestFocus(); activate(channel, null)
                                    }
                                    Spacer(Modifier.width(gap))
                                    TvGuideRowBlocks(channel, liveGridBlocks(channel.programs, 0, limit), window, now, unit, gap, scale,
                                        if (focusedRow && state.focused && !state.focus.channel) state.focus.cell(liveGridBlocks(channel.programs, 0, limit))?.block else null) { block ->
                                        moveTo(index, state.focus.copy(channel = false, minute = maxOf(block.begin, window))); requester.requestFocus(); activate(channel, block)
                                    }
                                }
                                TvLiveChannelMenu(
                                    channel = channel,
                                    expanded = menuChannel?.key() == channel.key(),
                                    playing = channel.id == playing,
                                    scale = scale,
                                    onDismiss = { menuChannel = null },
                                    onWatch = { if (channel.id == playing) resume() else watch(channel) },
                                    onFavourite = favourite?.let { toggle -> { toggle(channel) } },
                                    onSources = chooseSources?.takeIf { (channel.sourceCount ?: 0L) > 1L }?.let { pick -> { pick(channel) } },
                                )
                            }
                        }
                    }
                    if (top + fits >= rows.size) {
                        val footer = Modifier.fillMaxWidth()
                        when {
                            busy -> ListEndFooter(loading = true, noun = "channels", modifier = footer, television = true, scale = scale)
                            pageError != null -> ListEndFooter(failed = true, retry = more, noun = "channels", modifier = footer, television = true, scale = scale)
                            more == null -> ListEndFooter(ended = true, noun = "channels", modifier = footer, television = true, scale = scale)
                        }
                    }
                }
                if (now in window until window + LiveGridSpan) Box(Modifier.matchParentSize().padding(start = channelWidth + gap + nowX)) {
                    Box(Modifier.width(2.dp * scale).fillMaxHeight().background(LiveRed))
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
    scale: Float,
    onDismiss: () -> Unit,
    onWatch: () -> Unit,
    onFavourite: (() -> Unit)?,
    onSources: (() -> Unit)?,
) {
    val first = remember { FocusRequester() }
    val pending = LocalPendingMutation.current.isPending(liveFavoriteTarget(channel.id))
    PopoverMenu(expanded, onDismiss, paneTitle = "Channel actions", scale = scale, television = true) {
        PopoverMenuItem(if (playing) "Resume" else "Watch", Lucide.Play, requester = first, onClick = { onDismiss(); onWatch() })
        if (onFavourite != null || onSources != null) PopoverMenuDivider()
        onFavourite?.let { toggle ->
            PopoverMenuItem(
                if (pending) "Saving…" else favouriteActionLabel(channel.favorite),
                Lucide.Star,
                enabled = !pending,
                onClick = { onDismiss(); toggle() },
            )
        }
        onSources?.let { pick ->
            PopoverMenuItem("Sources (${channel.sourceCount})", Lucide.Layers, onClick = { onDismiss(); pick() })
        }
        PopoverMenuDivider()
        PopoverMenuItem("Cancel", Lucide.X, onClick = onDismiss)
    }
}

@Composable
private fun tvGuideNumberWidth(rows: List<LiveChannel>, scale: Float): Dp {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val numbers = rows.mapNotNull { it.number }.distinct()
    return remember(measurer, density, scale, numbers) {
        val style = androidx.compose.ui.text.TextStyle(fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold)
        val widest = numbers.maxOfOrNull { measurer.measure(it, style, softWrap = false).size.width } ?: 0
        maxOf(62.dp * scale, with(density) { widest.toDp() } + 1.dp)
    }
}

@Composable
internal fun TvGuideChannelCell(channel: LiveChannel, scale: Float, width: Dp, numberWidth: Dp, focusedRow: Boolean, lit: Boolean, playing: Boolean, click: () -> Unit) {
    val ink = if (lit) Palette.background else Palette.text
    Row(Modifier.width(width).fillMaxHeight().clip(RoundedCornerShape(10.dp * scale))
        .background(if (lit) Palette.text else if (focusedRow) Palette.surface3 else Palette.surface)
        .pointerClickable(onClick = click, shape = RoundedCornerShape(10.dp * scale)).padding(horizontal = 16.dp * scale),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        Text(channel.number.orEmpty(), Modifier.width(numberWidth), fontSize = (20 * scale).sp, lineHeight = (24 * scale).sp, fontWeight = FontWeight.SemiBold,
            color = when { playing -> if (lit) Color(0xFF1F5FA8) else TvGuidePlaying; lit -> TvGuideMuted; else -> Palette.secondary }, maxLines = 1, softWrap = false)
        TvGuideLogo(channel, 70.dp * scale, 46.dp * scale, 8.dp * scale, 5.dp * scale, 14f, scale)
        Text(channel.name, Modifier.weight(1f), fontSize = (20 * scale).sp, lineHeight = (24 * scale).sp, fontWeight = FontWeight.SemiBold,
            color = if ((channel.emptySlot || channel.isOffline()) && !lit) Palette.tertiary else ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val cellBadge = when {
            channel.isOffline() -> "Offline"
            !channel.qualityLabel.isNullOrBlank() -> channel.qualityLabel
            channel.sourceCountLabel() != null -> channel.sourceCountLabel()
            else -> null
        }
        cellBadge?.let { badge ->
            val badgeFill = when {
                lit -> Palette.background.copy(alpha = 0.14f)
                channel.isOffline() -> Palette.danger.copy(alpha = 0.16f)
                else -> Palette.raised
            }
            val badgeInk = when {
                lit -> Palette.background
                channel.isOffline() -> Palette.danger.copy(alpha = 0.85f)
                else -> Palette.secondary
            }
            TvGuideMetaPill(badge, scale, fill = badgeFill, ink = badgeInk, fontSize = 12f)
        }
        if (channel.favorite) FavouriteStar(true, 18.dp * scale, ink)
    }
}

@Composable
private fun TvChannelMetaBadges(channel: LiveChannel, scale: Float) {
    if (!channel.hasMetaBadges()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
        channel.qualityLabel?.takeIf { it.isNotBlank() }?.let { quality ->
            TvGuideMetaPill(quality, scale, fill = Palette.raised, ink = Palette.body)
        }
        channel.sourceCountLabel()?.let { sources ->
            TvGuideMetaPill(sources, scale, fill = Palette.surface3, ink = Palette.secondary)
        }
        if (channel.isOffline()) {
            TvGuideMetaPill("Offline", scale, fill = Palette.danger.copy(alpha = 0.16f), ink = Palette.danger.copy(alpha = 0.85f))
        }
    }
}

@Composable
private fun TvGuideMetaPill(label: String, scale: Float, fill: Color, ink: Color, fontSize: Float = 14f) {
    Text(
        label,
        Modifier.clip(RoundedCornerShape(6.dp * scale)).background(fill)
            .padding(horizontal = 8.dp * scale, vertical = 2.dp * scale),
        fontSize = (fontSize * scale).sp,
        lineHeight = (fontSize * 1.25f * scale).sp,
        fontWeight = FontWeight.SemiBold,
        color = ink,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun TvGuideRowBlocks(channel: LiveChannel, blocks: List<LiveGridBlock>, window: Int, now: Int, unit: Dp, gap: Dp, scale: Float,
    focused: LiveGridBlock?, click: (LiveGridBlock) -> Unit) {
    Box(Modifier.fillMaxWidth().fillMaxHeight()) {
        liveGridCells(blocks, window).forEach { cell ->
            val lit = cell.block == focused
            val programme = (cell.block as? LiveGridProgramme)?.program
            val fill = when {
                lit -> Palette.text
                programme != null && liveGridOnNow(cell.block, now) -> Palette.raised
                else -> Palette.surface
            }
            val shape = RoundedCornerShape(8.dp * scale)
            OwnFocusTreatment {
                Column(Modifier.offset(x = unit * (cell.begin - window)).width((unit * (cell.end - cell.begin) - gap).coerceAtLeast(1.dp)).fillMaxHeight()
                    .clip(shape).background(fill).pointerClickable(onClick = { click(cell.block) }, shape = shape).padding(horizontal = 16.dp * scale),
                    verticalArrangement = Arrangement.Center) {
                    if (programme == null) TvGuideLiveLabel(channel, 18f, scale, lit)
                    else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                            if (programme.start < window) Text("‹", fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp, color = if (lit) TvGuideMuted else Palette.tertiary)
                            Text(programme.title, Modifier.weight(1f, false), fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (lit) Palette.background else Palette.text)
                            programme.flag?.let { TvGuideFlag(it, scale) }
                        }
                        Text("${liveTime(programme.start)} – ${liveTime(programme.end)}", fontSize = (14 * scale).sp, lineHeight = (18 * scale).sp, maxLines = 1,
                            overflow = TextOverflow.Clip, softWrap = false, color = if (lit) TvGuideMuted else Palette.tertiary)
                    }
                }
            }
        }
    }
}
