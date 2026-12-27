@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.viptv.app.features.settings

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.FocusLazyRow as LazyRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.LocalTvColumnFocus
import org.viptv.app.components.LocalUnreadAccess
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusAfterAnswer
import org.viptv.app.components.claim
import org.viptv.app.components.readsInFull
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.retryState
import org.viptv.app.components.TvTextField
import org.viptv.app.components.TvUnreadPart
import org.viptv.app.components.requestFocusWhenPlaced
import org.viptv.app.components.tvHold
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvRetryAction
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.state.addonTarget
import org.viptv.app.components.tileGlyphSize
import org.viptv.app.components.ChipSkeleton
import org.viptv.app.components.SkeletonCard
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.IntegrationConnection

@Composable
internal fun TvAddonSettings(addons: List<IntegrationConnection>, enabled: Set<String>, local: Boolean, busy: Boolean,
    scale: Float, initial: FocusRequester, sidebar: FocusRequester, info: Map<String, TvAddonInfo>, toggle: (String, Boolean) -> Unit,
    install: () -> Unit, placeholderQr: Boolean, loaded: Boolean, error: String?, retry: () -> Unit, manage: Boolean, logos: Map<String, String>,
    initialAddonId: String?, configurableAddons: Set<String>, configure: (String) -> Unit,
    addonConfigure: org.viptv.app.state.AddonConfigureRequest?, dismissConfigure: () -> Unit,
    remove: (String) -> Unit, profileChanges: Boolean, reorder: ((List<String>) -> Unit)?,
    addonTracking: Map<String, org.viptv.app.connection.AddonTrackingStatus>,
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)?,
    retryTrackingConsent: ((String) -> Unit)?) {
    var query by remember { mutableStateOf("") }
    var provides by remember { mutableStateOf<AddonProvides?>(null) }
    var searching by remember { mutableStateOf(false) }
    var managingId by remember { mutableStateOf<String?>(null) }
    var restoreId by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<IntegrationConnection?>(null) }
    var wasSearching by remember { mutableStateOf(false) }
    val counts = remember(addons) { addonProvidesCounts(addons) }
    val shown = AddonFilter(query, provides).filtered(addons)
    var moved by remember { mutableStateOf<String?>(null) }
    val movedFocus = remember { FocusRequester() }
    val rowRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val listState = rememberPageListState()
    val targetRow = remember(shown, initialAddonId) { shown.indexOfFirst { it.id == initialAddonId } }
    val targetFocus = remember(initialAddonId) { FocusRequester() }
    LaunchedEffect(targetRow) { if (targetRow >= 0) listState.scrollToItem(targetRow) }
    val loading = !loaded && error == null && addons.isEmpty()
    val failedEmpty = error != null && addons.isEmpty()
    var onAdd by remember { mutableStateOf(false) }
    val chips = rememberPageListState()
    val chipRequesters = remember { mutableMapOf<Any, FocusRequester>() }
    val chip = { key: Any -> chipRequesters.getOrPut(key) { FocusRequester() } }
    val chipAbove = { chips.layoutInfo.visibleItemsInfo.firstOrNull { it.offset >= 0 }?.let { chip(it.key) } ?: FocusRequester.Default }
    val searchChip = chip("search")
    val unreadFocus = remember { FocusRequester() }
    val land: suspend () -> Unit = {
        val target = when {
            targetRow >= 0 -> targetFocus
            shown.isNotEmpty() || (addons.isEmpty() && manage) -> initial
            addons.isNotEmpty() -> searchChip
            else -> sidebar
        }
        if (!target.claim()) sidebar.claim()
    }
    val standIn = rememberTvStandIn(retryState(error != null, loading), failure = initial, land = land)
    TvFocusAfterAnswer(listOf(loading, error != null, addons.isEmpty()), waiting = loading, first = initial, section = sidebar,
        replaced = onAdd && targetRow < 0, opensPage = targetRow < 0) { listState.scrollToItem(0) }
    val movedRow = shown.indexOfFirst { it.id == moved }
    LaunchedEffect(movedRow) {
        if (movedRow >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == movedRow && it.offset >= 0 }) listState.animateScrollToItem(movedRow)
    }
    LaunchedEffect(managingId == null) {
        if (managingId == null) {
            if (moved != null) {
                withFrameNanos { }; runCatching { movedFocus.requestFocus() }; moved = null; restoreId = null
            } else if (restoreId != null) {
                val target = restoreId
                restoreId = null
                withFrameNanos { }
                runCatching { rowRequesters[target]?.requestFocus() }
            }
        }
    }
    val mutations = LocalPendingMutation.current
    var changed by remember { mutableStateOf<String?>(null) }
    val changedRow = rememberFailureReveal(changed?.let(::addonTarget))
    var focusedRow by remember { mutableStateOf<String?>(null) }
    var removed by remember { mutableStateOf<String?>(null) }
    var neighbour by remember { mutableStateOf<String?>(null) }
    val switch = { id: String, on: Boolean -> changed = id; removed = null; toggle(id, on) }
    val takeOut = { id: String ->
        val place = shown.indexOfFirst { it.id == id }
        neighbour = (shown.getOrNull(place + 1) ?: shown.getOrNull(place - 1))?.id
        changed = id; removed = id
        remove(id)
    }
    val takingOut = removed?.let { mutations.isPending(addonTarget(it)) } == true
    LaunchedEffect(takingOut) {
        val id = removed ?: return@LaunchedEffect
        val beside = neighbour?.let(rowRequesters::get) ?: initial
        if (takingOut) { withFrameNanos { }; beside.claim(); return@LaunchedEffect }
        val row = shown.indexOfFirst { it.id == id }
        val stayed = if (neighbour == null) onAdd else focusedRow == neighbour
        if (row < 0 || !stayed) return@LaunchedEffect
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == row && it.offset >= 0 }) listState.scrollToItem(row)
        withFrameNanos { }
        rowRequesters[id]?.claim()
    }
    val clear = { query = ""; provides = null }
    // Leaving the keyboard returns the D-pad to the chip that opened it.
    LaunchedEffect(searching) {
        if (searching) wasSearching = true
        else if (wasSearching) { withFrameNanos { }; runCatching { searchChip.requestFocus() } }
    }
    val across = if (placeholderQr) Modifier.width(760.dp * scale) else Modifier.fillMaxWidth()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvSettingsHeading("Add-ons", scale)
        if (error != null) {
            Text(error, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp)
            TvAction(standIn.watch().heightIn(min = 60.dp * scale).widthIn(min = 200.dp * scale), scale, requester = initial.takeIf { failedEmpty },
                left = sidebar, enabled = !busy, keepFocus = true, activate = retry) { tint ->
                Text("Retry", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        TvUnreadPart(LocalUnreadAccess.current.addons, scale, across,
            requester = if (addons.isEmpty() && !manage && !loading && !failedEmpty) initial else unreadFocus, left = sidebar, land = land)
        if (addons.isNotEmpty()) TvAddonFilterChips(across, chips, addons.size, query, provides, counts, chip, sidebar,
            searching, scale, startSearch = { searching = true }, select = { provides = it }, clear = clear)
        if (loading) ChipSkeleton(listOf(138.dp, 104.dp, 172.dp, 158.dp).map { it * scale }, 56.dp * scale, 28.dp * scale,
            across, gap = 12.dp * scale)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(60.dp * scale)) {
            // Inside the list its own focus search moves through every row: the page's TvFocusColumn clamp only knows composed rows and stops Down at the last visible one.
            CompositionLocalProvider(LocalTvColumnFocus provides null) {
                LazyColumn(Modifier.then(if (placeholderQr) Modifier.width(760.dp * scale) else Modifier.weight(1f)).fillMaxHeight(), state = listState, tvScale = scale,
                    contentPadding = PaddingValues(bottom = TvAddonListBottom * scale),
                    verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                    itemsIndexed(shown, key = { _, addon -> addon.id }) { index, addon ->
                        val write = addonTarget(addon.id)
                        val pending = mutations.isPending(write)
                        val target = addon.id == initialAddonId
                        val tracking = addonTracking[addon.id]?.takeIf { it.tracking }
                        val rowRequester = remember(addon.id) { rowRequesters.getOrPut(addon.id) { FocusRequester() } }
                        val canHold = (manage || profileChanges || tracking != null) && !busy
                        var focused by remember { mutableStateOf(false) }
                        Column(if (addon.id == changed) Modifier.bringIntoViewRequester(changedRow) else Modifier,
                            verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                        TvAction(Modifier.fillMaxWidth().heightIn(min = 100.dp * scale)
                            .tvHold(enabled = canHold) { managingId = addon.id }
                            .focusProperties { left = sidebar; if (index == 0) up = chipAbove() }
                            .focusRequester(rowRequester)
                            .then(if (target) targetFocus.requestFocusWhenPlaced().targetRing(scale)
                                else if (index == 0) Modifier.focusRequester(initial) else Modifier)
                            .then(if (addon.id == moved) Modifier.focusRequester(movedFocus) else Modifier)
                            .semantics { if (profileChanges) { role = Role.Switch; toggleableState = if (addon.id in enabled) ToggleableState.On else ToggleableState.Off } }, scale, ring = false, enabled = !busy && !pending, keepFocus = true,
                            onFocusedChanged = { focused = it; if (it) focusedRow = addon.id else if (focusedRow == addon.id) focusedRow = null },
                            background = Color(0xFF191919), arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale, vertical = 14.dp * scale),
                            activate = { if (profileChanges && addon.enabled && addon.capabilities.isNotEmpty()) switch(addon.id, addon.id !in enabled) }) { tint ->
                            AddonLogoTile(logos[addon.id], Modifier.size(60.dp * scale).clip(RoundedCornerShape(14.dp * scale))
                                .background(Color.White.copy(alpha = 0.08f)), Modifier.padding(6.dp * scale)) {
                                Box(Modifier.fillMaxSize().background(Color(info[addon.id]?.color ?: 0xFF3D6C88)), contentAlignment = Alignment.Center) {
                                    Text(info[addon.id]?.letter ?: addon.name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "A", color = Palette.text,
                                        fontSize = tileGlyphSize(32f / 60f, 60.dp * scale), fontWeight = FontWeight.Bold)
                                }
                            }
                            Spacer(Modifier.width(20.dp * scale))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                                Text(addon.name, color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                                if (tracking != null) {
                                    AddonTrackingBadge(tracking, television = true, scale = scale)
                                }
                                Text(info[addon.id]?.subtitle ?: if (!addon.enabled) "Disabled for this account" else addon.providesSummary(),
                                    Modifier.readsInFull(focused), color = tint.copy(alpha = 0.75f), fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (profileChanges) {
                                if (pending) MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = tint)
                                else TvSettingsSwitch(addon.id in enabled, scale)
                            }
                        }
                        MutationFailure(write, Modifier.padding(horizontal = 24.dp * scale), scale = scale * 1.7f, retry = false)
                        TvRetryAction(write, scale, Modifier.fillMaxWidth(), left = sidebar) { rowRequester.requestFocus(); mutations.retry(write) }
                        }
                    }
                    if (loading) item(key = "loading") {
                        ListRowSkeleton(rows = 3, artwork = 60.dp * scale, artworkRatio = 1f, gap = 12.dp * scale, scale = scale,
                            artworkGap = 20.dp * scale, artworkRadius = 14.dp * scale, card = SkeletonCard(12.dp * scale,
                                PaddingValues(horizontal = 24.dp * scale, vertical = 14.dp * scale), height = 100.dp * scale, color = Color(0xFF191919)),
                            remote = standIn.placeholder)
                    }
                    if (addons.isNotEmpty() && shown.isEmpty()) item(key = "no-matches") {
                        Text("No add-ons match.", Modifier.padding(horizontal = 24.dp * scale), fontSize = (22 * scale).sp, color = Palette.secondary)
                    }
                    item(key = "add") { if (manage) TvAction(Modifier.fillMaxWidth().heightIn(min = 100.dp * scale)
                        .focusProperties {
                            left = sidebar
                            down = FocusRequester.Cancel
                            if (addons.isEmpty()) { if (!failedEmpty) up = FocusRequester.Cancel } else if (shown.isEmpty()) up = chipAbove()
                        }
                        .then(if (shown.isEmpty() && !loading && !failedEmpty) Modifier.focusRequester(initial) else Modifier), scale, ring = false,
                        enabled = !busy, keepFocus = true, onFocusedChanged = { onAdd = it && addons.isEmpty() }, activate = { install() }, arrangement = Arrangement.Start,
                        contentPadding = PaddingValues(horizontal = 24.dp * scale)) {
                        Box(Modifier.size(60.dp * scale).background(it.copy(alpha = 0.1f), RoundedCornerShape(14.dp * scale)), contentAlignment = Alignment.Center) {
                            Icon(Lucide.Plus, "Add an add-on", Modifier.size(30.dp * scale), it)
                        }
                        Spacer(Modifier.width(20.dp * scale)); Text("Add an add-on", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    } }
                }
            }
            if (searching) TvAddonSearchPanel(query, { query = it.take(AddonSearchLimit) }, scale, finish = { searching = false })
            else if (placeholderQr) Column(Modifier.width(364.dp * scale).background(Color(0xFF191919), RoundedCornerShape(18.dp * scale)).padding(horizontal = 28.dp * scale, vertical = 28.dp * scale),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                    val side = minOf(maxHeight, 236.dp * scale)
                    if (side >= 200.dp * scale) Box(Modifier.size(side).background(Palette.text, RoundedCornerShape(14.dp * scale)), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Lucide.ScanQrCode, null, Modifier.size(72.dp * scale), Palette.background)
                            Text("[QR code]", color = Palette.background, fontSize = tileGlyphSize(32f / 236f, side), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Text("Scan to add one from your phone",
                    fontSize = (24 * scale).sp, lineHeight = (35 * scale).sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Text("or go to\nhttps://your-server.example/addons",
                    fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp, color = Palette.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
    managingId?.let { id -> addons.firstOrNull { it.id == id } }?.let { addon ->
        val move = { step: Int -> reorder?.let { save -> addonOrderAfterMove(addons, shown, addon.id, step)?.let { order -> { moved = addon.id; save(order) } } } }
        TvAddonManageDialog(addon, addon.id in enabled, addon.id in configurableAddons, busy, scale,
            toggle = { on -> switch(addon.id, on) },
            reconfigure = { restoreId = addon.id; managingId = null; configure(addon.id) },
            remove = { restoreId = addon.id; managingId = null; removing = addon },
            dismiss = { restoreId = addon.id; managingId = null },
            reorderable = reorder != null && manage && addons.size > 1, moveUp = move(-1), moveDown = move(1),
            tracking = addonTracking[addon.id],
            manageable = manage,
            profileChanges = profileChanges,
            setTrackingConsent = setTrackingConsent?.let { fn -> { consented, overlap -> fn(addon.id, consented, overlap) } },
            retryTrackingConsent = retryTrackingConsent?.let { fn -> { fn(addon.id) } })
    }
    removing?.let { addon ->
        val pending = mutations.isPending(addonTarget(addon.id))
        TvAddonRemoveDialog(addon, local, busy, pending, scale,
            confirm = { takeOut(addon.id); removing = null },
            dismiss = { if (!pending) removing = null })
    }
    addonConfigure?.let { request ->
        TvAddonConfigureDialog(request, scale, dismiss = dismissConfigure, newCode = { configure(request.addon) })
    }
}

// The row's own fill covers a border modifier, so the arrival ring is drawn over the fill instead.
@Composable
private fun Modifier.targetRing(scale: Float): Modifier {
    val accent = Palette.accent
    return drawWithContent {
        drawContent()
        val stroke = 2.dp.toPx() * scale
        drawRoundRect(accent, topLeft = Offset(stroke / 2, stroke / 2),
            size = Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f)),
            cornerRadius = CornerRadius((18.dp.toPx() - stroke / 2) * scale), style = Stroke(stroke))
    }
}

@Composable
private fun TvAddonFilterChips(modifier: Modifier, state: LazyListState, total: Int, query: String, provides: AddonProvides?, counts: Map<AddonProvides, Int>,
    chip: (Any) -> FocusRequester, sidebar: FocusRequester, searching: Boolean, scale: Float, startSearch: () -> Unit, select: (AddonProvides?) -> Unit, clear: () -> Unit) {
    LazyRow(modifier, state, horizontalArrangement = Arrangement.spacedBy(12.dp * scale), tvScale = scale) {
        item(key = "search") {
            TvAddonFilterChip("Search", Lucide.Search, searching || query.isNotBlank(), scale, chip("search"), left = sidebar, activate = startSearch)
        }
        item(key = "all") { TvAddonFilterChip("All ($total)", null, provides == null, scale, chip("all")) { select(null) } }
        AddonProvides.entries.forEach { entry ->
            val count = counts[entry] ?: return@forEach
            item(key = entry.name) {
                TvAddonFilterChip("${entry.label} ($count)", null, provides == entry, scale, chip(entry.name)) {
                    select(if (provides == entry) null else entry)
                }
            }
        }
        if (query.isNotBlank() || provides != null) item(key = "clear") { TvAddonFilterChip("Clear", Lucide.X, false, scale, chip("clear"), activate = clear) }
    }
}

@Composable
private fun TvAddonFilterChip(label: String, icon: ImageVector?, selected: Boolean, scale: Float, requester: FocusRequester, left: FocusRequester? = null, activate: () -> Unit) {
    TvAction(Modifier.heightIn(min = 56.dp * scale), scale, requester = requester, left = left, ring = false, cornerRadius = 28.dp * scale,
        background = if (selected) Palette.text.copy(alpha = 0.22f) else Color(0xFF191919),
        contentPadding = PaddingValues(horizontal = 22.dp * scale), activate = activate) { tint ->
        if (icon != null) { Icon(icon, null, Modifier.size(22.dp * scale), tint); Spacer(Modifier.width(10.dp * scale)) }
        Text(label, color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TvAddonSearchPanel(query: String, queryChange: (String) -> Unit, scale: Float, finish: () -> Unit) {
    Column(Modifier.width(520.dp * scale).imePadding().background(Color(0xFF191919), RoundedCornerShape(18.dp * scale))
        .padding(horizontal = 24.dp * scale, vertical = 24.dp * scale), verticalArrangement = Arrangement.spacedBy(14.dp * scale)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Search add-ons", Modifier.weight(1f), fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
            TvAction(Modifier.heightIn(min = 56.dp * scale), scale, contentPadding = PaddingValues(horizontal = 22.dp * scale), activate = finish) { tint ->
                Text("Done", color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        TvTextField(query, queryChange, scale, Modifier.fillMaxWidth(),
            placeholder = "Type part of a name", imeAction = ImeAction.Done, submit = finish, focusOnEnter = true, onEscape = finish)
    }
}

private val TvAddonListBottom = 72.dp
