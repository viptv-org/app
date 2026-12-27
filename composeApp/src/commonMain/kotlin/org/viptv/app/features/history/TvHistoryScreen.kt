package org.viptv.app.features.history

import org.viptv.app.components.CardPicture
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.pageRow
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.TextLineSkeleton
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.cardLookupKey
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Circle
import com.composables.icons.lucide.CircleCheck
import com.composables.icons.lucide.History
import com.composables.icons.lucide.Info
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import org.viptv.app.components.ListPageState
import org.viptv.app.components.LocalMenuMetrics
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.LocalTitleMenuPresence
import org.viptv.app.components.MenuFailure
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PopoverMenu
import org.viptv.app.components.PopoverMenuDivider
import org.viptv.app.components.PopoverMenuItem
import org.viptv.app.components.listPageState
import org.viptv.app.features.settings.TvConfirmDialog
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvLoadFailure
import org.viptv.app.components.TvPageEntry
import org.viptv.app.components.readsInFull
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.claim
import org.viptv.app.components.TvSurfaceInk
import org.viptv.app.components.tvFocusOutline
import org.viptv.app.components.tvHold
import org.viptv.app.components.tvListItem
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.LIST_TITLES
import org.viptv.app.state.watchedTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.TextButton

private data class TvHistoryEntry(val display: HistoryDisplay, val dayLabel: String?)

private fun List<HistoryDisplay>.tvHistoryEntries(): List<TvHistoryEntry> =
    distinctBy { cardLookupKey(it.entry.card) }.groupBy { it.dayLabel }.flatMap { (label, entries) ->
        entries.mapIndexed { index, display -> TvHistoryEntry(display, label.takeIf { index == 0 }) }
    }

@Composable
internal fun TvHistoryScreen(history: List<HistoryDisplay>, busy: Boolean, error: String?, open: (Card) -> Unit,
    clear: () -> Unit, back: () -> Unit = {}, correct: (HistoryDisplay, HistoryCorrection) -> Unit = { _, _ -> },
    retry: () -> Unit = {}) {
    var confirm by remember { mutableStateOf(false) }
    var resuming by remember { mutableStateOf<HistoryDisplay?>(null) }
    val restore = rememberPageRestore("history")
    val pageState = listPageState(history.size, busy, error)
    val entries = remember(history) { history.tvHistoryEntries() }
    val anchored = remember(entries, restore.lastKey) {
        entries.indexOfFirst { cardLookupKey(it.display.entry.card) == restore.lastKey }
    }
    val landing = remember(anchored, entries) { if (anchored >= 0) anchored else entries.indices.firstOrNull() }
    val first = remember { FocusRequester() }
    val clearFocus = remember { FocusRequester() }
    val actionsFocus = remember { FocusRequester() }
    val standIn = rememberTvStandIn(pageState, placeholder = first) { if (history.isEmpty()) first.claim() else restore.focus.claim() }
    TvPageEntry { restore.focus.requestPlacedFocus() }
    LaunchedEffect(pageState) {
        if (!standIn.movedAway && (pageState == ListPageState.Failed || pageState == ListPageState.Empty)) first.claim()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        Column(Modifier.fillMaxSize().padding(start = 96.dp * scale, end = 96.dp * scale, top = 96.dp * scale)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("History", fontSize = (40 * scale).sp, lineHeight = (48 * scale).sp,
                        letterSpacing = (-.8f * scale).sp, fontWeight = FontWeight.Bold)
                    Text("Everything watched on this profile, newest first.", color = Palette.secondary,
                        fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
                }
                TvAction(Modifier.heightIn(min = 64.dp * scale).widthIn(min = 260.dp * scale), scale,
                    requester = clearFocus, enabled = !busy && history.isNotEmpty(), keepFocus = busy && !standIn.retrying, activate = { confirm = true }) { tint ->
                    Text("Clear history", color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(32.dp * scale))
            if (pageState == ListPageState.Loading) Column {
                TextLineSkeleton(140.dp * scale, (24 * scale).sp, Modifier.padding(vertical = 16.dp * scale))
                ListRowSkeleton(artwork = 232.dp * scale, artworkRatio = 232f / 124f, gap = 12.dp * scale, scale = scale,
                    artworkGap = 24.dp * scale, artworkRadius = 10.dp * scale,
                    card = SkeletonCard(16.dp * scale, PaddingValues(12.dp * scale), 148.dp * scale, Color.White.copy(alpha = .06f)),
                    remote = standIn.placeholder)
            }
            else if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
            if (pageState == ListPageState.Failed) TvLoadFailure(error.orEmpty(), retry, scale, standIn.watch().padding(top = 96.dp * scale),
                title = "Couldn’t load history", requester = first)
            if (pageState == ListPageState.Empty) {
                Column(Modifier.padding(top = 96.dp * scale), verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                    Text("Nothing watched yet", fontSize = (32 * scale).sp, fontWeight = FontWeight.Bold)
                    Text("Titles you play show up here.", color = Palette.secondary, fontSize = (24 * scale).sp)
                    TvAction(Modifier.heightIn(min = 64.dp * scale).widthIn(min = 280.dp * scale), scale, primary = true,
                        requester = first, activate = back,
                        contentPadding = PaddingValues(horizontal = 24.dp * scale)) {
                        Text("Browse Home", color = it, fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            val list = rememberPageListState()
            PageRestore(list, restore, claimOnEntry = true, stayOnNav = standIn.movedAway, target = { landing })
            LazyColumn(Modifier.weight(1f), state = list, tvScale = scale,
                verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                itemsIndexed(entries, key = { _, entry -> cardLookupKey(entry.display.entry.card) }) { index, entry ->
                    val key = cardLookupKey(entry.display.entry.card)
                    TvHistoryRow(entry.display, scale, heading = entry.dayLabel,
                        modifier = Modifier.tvListItem(index).pageAnchor(restore, key, index, target = landing == index),
                        open = { restore.mark(key, index); open(it) },
                        correct = { correct(entry.display, it) },
                        resumeAt = { resuming = it })
                }
                if (history.isNotEmpty() && !busy && error != null) item(key = "footer") {
                    ListEndFooter(failed = true, retry = retry, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                } else if (history.isNotEmpty() && busy) item(key = "footer") {
                    ListEndFooter(loading = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                } else if (history.isNotEmpty() && !busy && error == null) item(key = "footer") {
                    ListEndFooter(ended = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                }
            }
            if (history.isNotEmpty()) {
                val target = landing?.let { entries.getOrNull(it)?.display }
                val saving = target != null && LocalPendingMutation.current.isPending(watchedTarget(target.entry.card))
                Row(Modifier.fillMaxWidth().padding(top = 12.dp * scale, bottom = 96.dp * scale),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                    Text(target?.entry?.card?.title?.let { "“$it”" }.orEmpty(), Modifier.weight(1f).readsInFull(true), color = Palette.secondary,
                        fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TvAction(Modifier.heightIn(min = 64.dp * scale).widthIn(min = 360.dp * scale), scale, requester = actionsFocus,
                        enabled = target != null && !saving, keepFocus = saving, activate = {
                            target?.let { correct(it, if (it.watched) HistoryCorrection.Unwatched else HistoryCorrection.Watched) }
                        }, contentPadding = PaddingValues(horizontal = 24.dp * scale)) {
                        Text(if (saving) "Saving…" else if (target?.watched == true) "Mark unwatched" else "Mark watched", color = it,
                            fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
                    }
                    if ((target?.duration ?: 0.0) > 0.0) TvAction(Modifier.heightIn(min = 64.dp * scale).widthIn(min = 280.dp * scale), scale,
                        enabled = !saving, keepFocus = saving, activate = { target?.let { resuming = it } }, contentPadding = PaddingValues(horizontal = 24.dp * scale)) {
                        Text("Resume at…", color = it, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    if (confirm) TvConfirmDialog(scale, "Clear history?", "This removes viewing history for this profile.", confirm = "Clear",
        danger = true, onConfirm = { clear(); confirm = false }, onDismiss = { confirm = false })
    resuming?.let { display ->
        ResumePositionDialog(display.position.toLong(), display.duration, onDismiss = { resuming = null },
            onSave = { seconds -> resuming = null; correct(display, HistoryCorrection.Position(seconds)) },
            television = true, scale = scale)
    }
    }
}

@Composable
private fun TvHistoryRow(entry: HistoryDisplay, scale: Float, heading: String? = null,
    modifier: Modifier = Modifier, open: (Card) -> Unit, correct: (HistoryCorrection) -> Unit,
    resumeAt: (HistoryDisplay) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val surface = TvSurfaceInk(focused, Palette.accent)
    var menuOpen by remember { mutableStateOf(false) }
    var wasMenuOpen by remember { mutableStateOf(false) }
    var openingDialog by remember { mutableStateOf(false) }
    val rowFocus = remember { FocusRequester() }
    val card = entry.entry.card
    val shape = RoundedCornerShape(16.dp * scale)
    val progress = entry.progressFraction()
    val headingStyle = LocalTextStyle.current.merge(TextStyle(fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary))
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val headingSpace = remember(heading, scale, density, headingStyle, measurer) {
        if (heading == null) 0.dp else (with(density) {
            measurer.measure(heading, headingStyle, maxLines = 1, softWrap = false).size.height.toDp()
        } + 32.dp * scale)
    }
    LaunchedEffect(menuOpen) {
        if (menuOpen) wasMenuOpen = true
        else if (wasMenuOpen) {
            wasMenuOpen = false
            val skip = openingDialog
            openingDialog = false
            if (!skip) {
                withFrameNanos { }
                runCatching { rowFocus.requestFocus() }
            }
        }
    }
    Box(modifier.fillMaxWidth()
        .focusRequester(rowFocus)
        .focusProperties { this.left = FocusRequester.Cancel; this.right = FocusRequester.Cancel }
        .onFocusLook { focused = it }
        .tvHold(enabled = !menuOpen, onHold = { menuOpen = true })
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, shape = shape) { open(card) }) {
        if (heading != null) Text(heading, Modifier.align(Alignment.TopStart).padding(top = 16.dp * scale, bottom = 4.dp * scale)
            .semantics(mergeDescendants = true) { heading() }, style = headingStyle, maxLines = 1, softWrap = false)
        Box(Modifier.fillMaxWidth().padding(top = headingSpace)) {
            Row(Modifier.pageRow().fillMaxWidth().heightIn(min = 148.dp * scale)
                .graphicsLayer { this.shape = shape; shadowElevation = if (focused) 24.dp.toPx() * scale else 0f; clip = false }
                .background(if (focused) Palette.text else Color.White.copy(alpha = .06f), shape)
                .tvFocusOutline(focused, 16.dp * scale, scale)
                .padding(12.dp * scale), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                Box(Modifier.width(232.dp * scale).height(124.dp * scale).clip(RoundedCornerShape(10.dp * scale)).background(Palette.surface)) {
                    CardPicture(card, card.title)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                    Text(card.title, Modifier.readsInFull(focused), fontSize = (28 * scale).sp, lineHeight = (34 * scale).sp, fontWeight = FontWeight.SemiBold,
                        color = surface.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    entry.captionLines().forEach { line ->
                        Text(line, Modifier.readsInFull(focused), fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp,
                            color = surface.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    entry.importedNote()?.let { note ->
                        Text(note, Modifier.readsInFull(focused), fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp,
                            color = surface.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (progress > 0.0 && progress < 1.0) {
                    Text("${(progress * 100).toInt()}% watched", fontSize = (22 * scale).sp,
                        color = surface.secondary)
                }
            }
            TvHistoryRowMenu(
                entry = entry,
                expanded = menuOpen,
                scale = scale,
                onDismiss = { menuOpen = false },
                onOpen = { openingDialog = true; open(card) },
                onToggleWatched = { correct(if (entry.watched) HistoryCorrection.Unwatched else HistoryCorrection.Watched) },
                onResumeAt = { openingDialog = true; resumeAt(entry) },
            )
        }
    }
}

@Composable
private fun TvHistoryRowMenu(
    entry: HistoryDisplay,
    expanded: Boolean,
    scale: Float,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onToggleWatched: () -> Unit,
    onResumeAt: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val mark = remember { FocusRequester() }
    val target = watchedTarget(entry.entry.card)
    val pending = LocalPendingMutation.current.isPending(target)
    val presence = LocalTitleMenuPresence.current
    val dismiss = { presence.closed(listOf(target)); onDismiss() }
    if (expanded) DisposableEffect(target) {
        presence.opened(listOf(target))
        onDispose { presence.closed(listOf(target)) }
    }
    PopoverMenu(expanded, dismiss, paneTitle = "History actions", scale = scale, television = true) {
        PopoverMenuItem("View details", Lucide.Info, requester = first, onClick = { dismiss(); onOpen() })
        PopoverMenuDivider()
        Box(Modifier.focusRequester(mark)) {
            PopoverMenuItem(if (pending) "Saving…" else if (entry.watched) "Mark unwatched" else "Mark watched",
                if (entry.watched) Lucide.Circle else Lucide.CircleCheck,
                onClick = { dismiss(); if (!pending) onToggleWatched() })
        }
        MenuFailure(target, mark, Modifier.padding(horizontal = LocalMenuMetrics.current.outerPadding))
        if (entry.duration > 0.0) PopoverMenuItem("Resume at…", Lucide.History, enabled = !pending, onClick = { dismiss(); onResumeAt() })
        PopoverMenuDivider()
        PopoverMenuItem("Cancel", Lucide.X, onClick = dismiss)
    }
}
