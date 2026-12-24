package org.viptv.app.features.entry

import org.viptv.app.components.FocusLazyRow as LazyRow
import org.viptv.app.components.ImageWithFallback
import org.viptv.app.components.InputDialog
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.AppTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.TvAction
import org.viptv.app.components.tvCardFocusOutline
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvTextField
import kotlin.math.abs

@Composable
internal fun AvatarPicker(profile: Profile?, busy: Boolean, layout: AvatarPickerLayout, dismiss: () -> Unit,
    choose: (AvatarPick, String) -> Unit, pinAvailable: Boolean = true) {
    val needsPin = profile.requiresLocalPin(pinAvailable)
    SecureWindow(secure = needsPin, dialog = true)
    InputDialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .75f)), contentAlignment = Alignment.Center) {
            val metrics = AvatarPickerMetrics.of(layout, maxWidth)
            val phone = layout == AvatarPickerLayout.Phone
            Column(Modifier.then(if (phone) Modifier.fillMaxSize() else Modifier.width(metrics.panel).heightIn(max = maxHeight - metrics.margin * 2))
                .clip(RoundedCornerShape(if (phone) 0.dp else metrics.radius))
                .background(Palette.surface).padding(metrics.padding)) {
                var pin by remember(profile?.id) { mutableStateOf("") }
                val pinField = remember { FocusRequester() }
                if (layout == AvatarPickerLayout.Television && needsPin) LaunchedEffect(Unit) {
                    repeat(60) { if (runCatching { pinField.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Choose an avatar", Modifier.weight(1f), fontSize = metrics.title, fontWeight = FontWeight.Bold)
                    PickerButton("Cancel", layout, metrics, enabled = true, activate = dismiss)
                }
                AvatarChooser(profile?.avatarPick(), layout, metrics, enabled = !busy && (!needsPin || pin.length in 4..8),
                    pick = { choose(it, pin) }, focusOnOpen = layout != AvatarPickerLayout.Phone && !needsPin) {
                    val change: (String) -> Unit = { next -> if (next.length <= 8 && next.all(Char::isDigit)) pin = next }
                    if (needsPin && layout == AvatarPickerLayout.Television) TvTextField(pin, change, metrics.scale, Modifier.padding(top = metrics.gap).width(560.dp * metrics.scale),
                        label = "Current PIN", secret = true, numeric = true, autocomplete = "one-time-code", requester = pinField)
                    else if (needsPin) AppTextField(pin, change,
                        Modifier.padding(top = metrics.gap).focusRequester(pinField), label = "Current PIN",
                        visualTransformation = PasswordVisualTransformation(), autocomplete = "one-time-code")
                }
            }
        }
    }
}

private enum class AvatarFocus { Chips, Grid, Pager }

@Composable
internal fun ColumnScope.AvatarChooser(selected: AvatarPick?, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics, enabled: Boolean,
    pick: (AvatarPick) -> Unit, focusOnOpen: Boolean,
    downOut: (() -> Unit)? = null, onReturnFromBelow: ((() -> Unit) -> Unit)? = null,
    extra: @Composable () -> Unit = {}) {
    when (val state = rememberAvatarCatalog()) {
        is AvatarCatalogState.Ready -> AvatarCatalogPage(state.catalog, selected, layout, metrics, enabled, pick, focusOnOpen,
            downOut, onReturnFromBelow, extra)
        else -> Text(if (state == AvatarCatalogState.Loading) "Loading avatars…" else "Avatars are unavailable on this device.",
            Modifier.padding(top = metrics.gap), color = Palette.secondary, fontSize = metrics.body)
    }
}

@Composable
private fun ColumnScope.AvatarCatalogPage(catalog: AvatarCatalog, selected: AvatarPick?, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics,
    enabled: Boolean, pick: (AvatarPick) -> Unit, focusOnOpen: Boolean,
    downOut: (() -> Unit)?, onReturnFromBelow: ((() -> Unit) -> Unit)?, extra: @Composable () -> Unit) {
    val marked = selected?.takeIf { catalog.avatarPath(it.style, it.choice) != null }
        ?: DEFAULT_AVATAR.takeIf { catalog.avatarPath(it.style, it.choice) != null }
    val opening = marked ?: AvatarPick(catalog.worlds.first().style, 1)
    var style by remember { mutableStateOf(opening.style) }
    val worldIndex = catalog.worlds.indexOfFirst { it.style == style }.coerceAtLeast(0)
    val world = catalog.worlds[worldIndex]
    val paging = AvatarPaging(world.count, layout.pageSize)
    var page by remember { mutableStateOf(paging.pageOf(opening.choice)) }
    var active by remember { mutableStateOf((opening.choice - 1) % layout.pageSize) }
    var pagerNext by remember { mutableStateOf(true) }
    var focusedTile by remember { mutableStateOf<Int?>(null) }
    var focusTo by remember { mutableStateOf(if (focusOnOpen) AvatarFocus.Grid else null) }
    var focusSerial by remember { mutableIntStateOf(0) }
    val requestFocusTarget: (AvatarFocus) -> Unit = { target -> focusTo = target; focusSerial++ }
    val choices = paging.choices(page).toList()
    val tile = active.coerceIn(0, (choices.size - 1).coerceAtLeast(0))
    val chips = remember(catalog) { List(catalog.worlds.size) { FocusRequester() } }
    val tiles = remember { List(layout.pageSize) { FocusRequester() } }
    val previous = remember { FocusRequester() }
    val next = remember { FocusRequester() }
    val chipList = rememberPageListState()
    val wraps = layout == AvatarPickerLayout.Desktop
    val density = LocalDensity.current
    val chipScrollInsetPx = with(density) { (metrics.chip * 1.1f).roundToPx() }

    SideEffect {
        onReturnFromBelow?.invoke { requestFocusTarget(if (paging.pages > 1) AvatarFocus.Pager else AvatarFocus.Grid) }
    }

    LaunchedEffect(worldIndex, wraps) {
        if (!wraps) chipList.scrollToItem(worldIndex, -chipScrollInsetPx)
    }

    LaunchedEffect(focusTo, focusSerial, style, page, tile, pagerNext) {
        val target = when (focusTo ?: return@LaunchedEffect) {
            AvatarFocus.Chips -> { if (!wraps) chipList.scrollToItem(worldIndex, -chipScrollInsetPx); chips[worldIndex] }
            AvatarFocus.Grid -> tiles[tile]
            AvatarFocus.Pager -> if (pagerNext) next else previous
        }
        repeat(60) {
            if (runCatching { target.requestFocus() }.getOrDefault(false)) { focusTo = null; return@LaunchedEffect }
            withFrameNanos { }
        }
    }
    val showWorld: (Int) -> Unit = { index ->
        val chosen = catalog.worlds[index]
        style = chosen.style
        page = if (chosen.style == marked?.style) AvatarPaging(chosen.count, layout.pageSize).pageOf(marked.choice) else 0
        active = if (chosen.style == marked?.style) (marked.choice - 1) % layout.pageSize else 0
    }
    val turn: (Boolean, Int) -> Unit = { forward, row ->
        page = if (forward) paging.next(page) else paging.previous(page)
        val count = paging.choices(page).count()
        active = (row * layout.columns + if (forward) 0 else layout.columns - 1).coerceAtMost(count - 1)
    }
    val turnByButton: (Boolean) -> Unit = { forward ->
        page = if (forward) paging.next(page) else paging.previous(page)
        active = 0
        pagerNext = forward
        if (layout == AvatarPickerLayout.Television) requestFocusTarget(AvatarFocus.Grid)
    }

    Text("${catalog.total} avatars. Pick a world, then pick your character.", Modifier.padding(top = metrics.gap / 2),
        color = Palette.secondary, fontSize = metrics.body, lineHeight = metrics.body * 1.3f)
    extra()
    WorldChips(catalog.worlds, worldIndex, wraps, metrics, chipList, chips, select = showWorld,
        key = { event ->
            when (event.key) {
                Key.DirectionLeft -> { if (worldIndex > 0) { showWorld(worldIndex - 1); requestFocusTarget(AvatarFocus.Chips) }; true }
                Key.DirectionRight -> { if (worldIndex < catalog.worlds.lastIndex) { showWorld(worldIndex + 1); requestFocusTarget(AvatarFocus.Chips) }; true }
                Key.DirectionDown -> { requestFocusTarget(AvatarFocus.Grid); true }
                else -> false
            }
        })
    BoxWithConstraints(Modifier.weight(1f, fill = false).fillMaxWidth()
        .pointerInput(paging.pages) {
            var travel = 0f
            detectHorizontalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
                if (abs(travel) > with(density) { 48.dp.toPx() } && paging.pages > 1) turnByButton(travel < 0)
            }) { _, amount -> travel += amount }
        }, contentAlignment = Alignment.Center) {
        val rows = (layout.pageSize + layout.columns - 1) / layout.columns
        val captioned = world.names.any { it != null }
        val captionGap = metrics.gap / 4
        val captionHeight = if (captioned) with(density) { (metrics.body * CAPTION_SCALE * 1.3f).toDp() } + captionGap else 0.dp
        val size = minOf(metrics.tile, (maxWidth - metrics.gap * (layout.columns - 1)) / layout.columns,
            (maxHeight - metrics.gap * (rows - 1)) / rows - captionHeight).coerceAtLeast(24.dp)
        Column(verticalArrangement = Arrangement.spacedBy(metrics.gap)) {
            choices.chunked(layout.columns).forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(metrics.gap)) {
                    row.forEachIndexed { columnIndex, choice ->
                        val index = rowIndex * layout.columns + columnIndex
                        val avatar = AvatarPick(world.style, choice)
                        Column(Modifier.width(size)) {
                            AvatarTile(catalog.avatarUri(world.style, choice), world.label(choice), avatar == marked, enabled, size, metrics,
                                Modifier.focusRequester(tiles[index]).focusProperties { canFocus = index == tile }
                                    .onFocusChanged { if (it.isFocused) { active = index; focusedTile = index } else if (focusedTile == index) focusedTile = null }
                                    .onPreviewKeyEvent { event ->
                                        event.type == KeyEventType.KeyDown && gridKey(event, index, choices.size, layout.columns, paging.pages > 1,
                                            move = { active = it; requestFocusTarget(AvatarFocus.Grid) },
                                            turn = { forward -> turn(forward, index / layout.columns); requestFocusTarget(AvatarFocus.Grid) },
                                            up = { requestFocusTarget(AvatarFocus.Chips) },
                                            down = {
                                                if (paging.pages > 1) { pagerNext = true; requestFocusTarget(AvatarFocus.Pager) }
                                                else downOut?.invoke()
                                            })
                                    }) { pick(avatar) }
                            if (captioned) AvatarCaption(world.characterName(choice).orEmpty(), enabled, metrics,
                                Modifier.padding(top = captionGap).height(captionHeight - captionGap))
                        }
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = metrics.gap), verticalAlignment = Alignment.CenterVertically) {
        val pagerKeys = Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.DirectionLeft, Key.DirectionRight -> { pagerNext = event.key == Key.DirectionRight; requestFocusTarget(AvatarFocus.Pager); true }
                Key.DirectionUp -> { requestFocusTarget(AvatarFocus.Grid); true }
                Key.DirectionDown -> { downOut?.let { it(); true } ?: false }
                else -> false
            }
        }
        PickerButton("Previous", layout, metrics, enabled = paging.pages > 1,
            modifier = Modifier.focusRequester(previous).focusProperties { canFocus = !pagerNext }.then(pagerKeys)) { turnByButton(false) }
        val focusedName = focusedTile?.let(choices::getOrNull)?.let(world::characterName)
        Text("${focusedName ?: world.name} · ${page + 1} / ${paging.pages}", Modifier.weight(1f), color = Palette.secondary,
            fontSize = metrics.body, lineHeight = metrics.body * 1.3f, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        PickerButton("Next", layout, metrics, enabled = paging.pages > 1,
            modifier = Modifier.focusRequester(next).focusProperties { canFocus = pagerNext }.then(pagerKeys)) { turnByButton(true) }
    }
}

private fun gridKey(event: KeyEvent, index: Int, count: Int, columns: Int, pages: Boolean, move: (Int) -> Unit,
    turn: (Boolean) -> Unit, up: () -> Unit, down: () -> Unit): Boolean {
    val row = index / columns
    val column = index % columns
    val lastRow = (count - 1) / columns
    when (event.key) {
        Key.DirectionLeft -> if (column > 0) move(index - 1) else if (pages) turn(false)
        Key.DirectionRight -> if (column < columns - 1 && index + 1 < count) move(index + 1) else if (pages) turn(true)
        Key.DirectionUp -> if (row > 0) move(index - columns) else up()
        Key.DirectionDown -> if (row < lastRow) move(minOf(index + columns, count - 1)) else down()
        else -> return false
    }
    return true
}

@Composable
private fun AvatarCaption(name: String, enabled: Boolean, metrics: AvatarPickerMetrics, modifier: Modifier) {
    Text(name, modifier.fillMaxWidth().semantics { hideFromAccessibility() }, color = if (enabled) Palette.secondary else Palette.tertiary,
        fontSize = metrics.body * CAPTION_SCALE, lineHeight = metrics.body * CAPTION_SCALE * 1.3f, textAlign = TextAlign.Center, maxLines = 1,
        overflow = TextOverflow.Ellipsis)
}

private const val CAPTION_SCALE = .85f

@Composable
private fun WorldChips(worlds: List<AvatarWorld>, selected: Int, wraps: Boolean, metrics: AvatarPickerMetrics, list: LazyListState,
    requesters: List<FocusRequester>, select: (Int) -> Unit, key: (KeyEvent) -> Boolean) {
    val padding = Modifier.padding(vertical = metrics.gap)
    val chip: @Composable (Int, AvatarWorld) -> Unit = { index, world ->
        WorldChip(world.name, index == selected, metrics, Modifier.focusRequester(requesters[index])
            .focusProperties { canFocus = index == selected }
            .onPreviewKeyEvent { event -> event.type == KeyEventType.KeyDown && key(event) }) { select(index) }
    }
    if (!wraps) {
        LazyRow(padding.fillMaxWidth().edgeFade(list, metrics.chip), list, tvScale = 0f, horizontalArrangement = Arrangement.spacedBy(metrics.gap / 2)) {
            itemsIndexed(worlds, key = { _, world -> world.style }) { index, world -> chip(index, world) }
        }
    } else FlowRow(padding, horizontalArrangement = Arrangement.spacedBy(metrics.gap / 2),
        verticalArrangement = Arrangement.spacedBy(metrics.gap / 2)) {
        worlds.forEachIndexed { index, world -> chip(index, world) }
    }
}

private fun Modifier.edgeFade(list: LazyListState, width: Dp): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val start = list.canScrollBackward
        val end = list.canScrollForward
        if (!start && !end || size.width <= 0f) return@drawWithContent
        val edge = (width.toPx() / size.width).coerceIn(0f, .5f)
        drawRect(Brush.horizontalGradient(0f to if (start) Color.Transparent else Color.Black, edge to Color.Black,
            1f - edge to Color.Black, 1f to if (end) Color.Transparent else Color.Black), blendMode = BlendMode.DstIn)
    }

@Composable
private fun WorldChip(name: String, selected: Boolean, metrics: AvatarPickerMetrics, modifier: Modifier, select: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Box(modifier.heightIn(min = metrics.chip).onFocusLook { focused = it }
        .clip(shape).background(if (selected) Palette.text else Palette.raised)
        .then(if (focused && selected) Modifier.border(3.dp * metrics.scale, Palette.accent, shape) else Modifier)
        .tvCardFocusOutline(focused && !selected, metrics.chip / 2, metrics.scale)
        .pointerSelectable(selected, role = Role.Tab, onClick = select, shape = shape)
        .padding(horizontal = metrics.chip / 2.4f, vertical = 6.dp * metrics.scale),
        contentAlignment = Alignment.Center) {
        Text(name, color = if (selected) Palette.background else Palette.text, fontSize = metrics.body, lineHeight = metrics.body * 1.25f,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun AvatarTile(uri: String?, label: String, marked: Boolean, enabled: Boolean, size: Dp, metrics: AvatarPickerMetrics,
    modifier: Modifier, pick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val radius = minOf(metrics.tileRadius, size / 5)
    val shape = RoundedCornerShape(radius)
    // Clipped before `selectable` so its focus/press layer follows the tile's corners.
    Box(modifier.size(size).onFocusLook { focused = it }.clip(shape)
        .semantics { contentDescription = label }
        .pointerSelectable(marked, enabled = enabled, role = Role.RadioButton, onClick = pick)
        .tvCardFocusOutline(focused, radius, metrics.scale, width = 4.dp)) {
        ImageWithFallback(uri, null, Modifier.fillMaxSize().background(Color(0xFF0E0E10))
            .then(if (marked) Modifier.border(3.dp * metrics.scale, Palette.accent, shape) else Modifier),
            contentScale = ContentScale.Crop, alpha = if (enabled) 1f else .45f) {
            Text(label, Modifier.padding(size / 16), color = if (enabled) Palette.secondary else Palette.tertiary,
                fontSize = (size.value / 8).sp, lineHeight = (size.value / 8 * 1.25f).sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (marked) Box(Modifier.align(Alignment.TopEnd).padding(size / 16).size(size / 4.5f)
            .clip(CircleShape).background(Palette.accent), contentAlignment = Alignment.Center) {
            Icon(Lucide.Check, null, Modifier.fillMaxSize(.66f), tint = Palette.background)
        }
    }
}

@Composable
internal fun PickerButton(label: String, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics, enabled: Boolean,
    modifier: Modifier = Modifier, primary: Boolean = false, keepFocus: Boolean = false, activate: () -> Unit) {
    if (layout == AvatarPickerLayout.Television) TvAction(modifier.heightIn(min = 64.dp * metrics.scale).widthIn(min = 180.dp * metrics.scale),
        metrics.scale, primary = primary, enabled = enabled, keepFocus = keepFocus, activate = activate,
        contentPadding = PaddingValues(horizontal = 28.dp * metrics.scale, vertical = 12.dp * metrics.scale)) {
        Text(label, color = it, fontSize = metrics.body, lineHeight = metrics.body * 1.25f, fontWeight = FontWeight.Bold)
    } else if (primary) org.viptv.app.components.Button(activate, modifier.heightIn(min = 44.dp), enabled = enabled) {
        Text(label, fontSize = metrics.body, fontWeight = FontWeight.Bold)
    } else TextButton(activate, modifier.heightIn(min = 44.dp), enabled = enabled) { Text(label, fontSize = metrics.body) }
}

internal data class AvatarPickerMetrics(val scale: Float, val panel: Dp, val margin: Dp, val padding: Dp, val radius: Dp, val gap: Dp,
    val tile: Dp, val tileRadius: Dp, val chip: Dp, val title: TextUnit, val body: TextUnit) {
    companion object {
        fun of(layout: AvatarPickerLayout, width: Dp): AvatarPickerMetrics = when (layout) {
            AvatarPickerLayout.Television -> (width / 1920.dp).let { s ->
                AvatarPickerMetrics(s, 1440.dp * s, 32.dp * s, 56.dp * s, 28.dp * s, 24.dp * s, 168.dp * s, 24.dp * s, 60.dp * s, (44 * s).sp, (24 * s).sp)
            }
            AvatarPickerLayout.Desktop -> {
                val panel = minOf(width - 48.dp, 920.dp)
                val padding = if (width < 1100.dp) 24.dp else 32.dp
                val gap = 16.dp
                AvatarPickerMetrics(1f, panel, 24.dp, padding, 20.dp, gap, (panel - padding * 2 - gap * 5) / 6, 16.dp, 40.dp, 26.sp, 15.sp)
            }
            AvatarPickerLayout.Phone -> {
                val padding = 20.dp; val gap = 12.dp
                AvatarPickerMetrics(1f, width, 0.dp, padding, 0.dp, gap, (width - padding * 2 - gap * 2) / 3, 16.dp, 40.dp, 24.sp, 14.sp)
            }
        }
    }
}

internal enum class AvatarPickerLayout(val columns: Int, val pageSize: Int) {
    Phone(3, 15), Desktop(6, 18), Television(6, 18)
}

internal data class AvatarPaging(val count: Int, val size: Int) {
    val pages = maxOf(1, (count + size - 1) / size)
    fun next(page: Int) = (page + 1) % pages
    fun previous(page: Int) = (page - 1 + pages) % pages
    fun choices(page: Int): IntRange = (page * size + 1)..minOf(count, (page + 1) * size)
    fun pageOf(choice: Int) = ((choice - 1) / size).coerceIn(0, pages - 1)
}
