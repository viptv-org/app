package org.viptv.app.features.downloads

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.Surface as PlainSurface
import org.viptv.app.components.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import kotlinx.coroutines.launch
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberTextFit
import org.viptv.app.downloads.DownloadItem
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadShare
import org.viptv.app.downloads.DownloadState
import org.viptv.app.format.sizeLabel
import org.viptv.app.theme.Palette

@Composable
internal fun DownloadsScreen(actions: DownloadActions, offline: Boolean, browse: () -> Unit, showTitle: Boolean,
    status: org.viptv.app.components.OfflineStatus? = null, preferences: org.viptv.app.connection.ProfilePreferences? = null) {
    val items by actions.downloads.items.collectAsState()
    val overview by actions.downloads.overview.collectAsState()
    val storage by actions.downloads.storage.collectAsState()
    val settings by actions.downloads.settings.collectAsState()
    val evicted by actions.downloads.evictionNotice.collectAsState()
    DisposableEffect(actions) { onDispose { if (actions.downloads.evictionNotice.value > 0) actions.downloads.dismissEvictionNotice() } }
    val sections = remember(items, overview.others) { downloadSections(items, overview.others) }
    val deleteFocus = remember { DeleteFocus() }
    deleteFocus.order = remember(sections) { sections.filter { it.owner != null }.flatMap { section -> section.groups.flatMap { it.items } }.map { it.id } }
    val watched = remember(items) { deletableWatched(items) }
    val waitingForSpace = items.any { it.state == DownloadState.WaitingForSpace }
    val now = remember(items) { actions.clock() }
    var limitDialog by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<PendingDelete?>(null) }
    var detailsId by remember { mutableStateOf<String?>(null) }
    val showDetails = { id: String -> detailsId = id }
    val list = rememberPageListState()
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val phone = maxWidth < 640.dp
        val gutter = if (phone) 16.dp else 40.dp
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = gutter, end = gutter,
            top = if (phone) 8.dp else 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showTitle || offline) item(key = "title") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (showTitle) Text(DOWNLOADS_TITLE, Modifier.semantics { heading() }, fontSize = 28.sp, letterSpacing = (-0.56).sp, fontWeight = FontWeight.Bold)
                    if (offline) org.viptv.app.components.OfflineLine(status ?: org.viptv.app.components.OfflineStatus(org.viptv.app.state.OfflineCause.NoNetwork))
                }
            }
            if (evicted > 0) item(key = "evicted") {
                DownloadsNotice(Lucide.Info, evictionNotice(evicted), null, null) { actions.downloads.dismissEvictionNotice() }
            }
            if (waitingForSpace) item(key = "space") {
                DownloadsNotice(Lucide.HardDrive, STORAGE_LIMIT_REACHED, STORAGE_LIMIT_BODY, listOf(
                    "Raise limit" to { limitDialog = true },
                    "Manage" to {
                        val index = largestGroupIndex(sections, before = (if (showTitle || offline) 1 else 0) + (if (evicted > 0) 1 else 0) + 2)
                        scope.launch { list.animateScrollToItem(index) }
                    }), null)
            }
            if (items.isNotEmpty() || overview.others.isNotEmpty() || overview.otherServers != null) item(key = "storage") {
                StorageSummary(storage, settings, phone, listOfNotNull(
                    ("Delete watched" to {
                        watched.forEach { actions.downloads.delete(it.id) }
                        actions.notice(deletedWatchedNotice(watched.size))
                    }).takeIf { watched.isNotEmpty() },
                    (DELETE_ALL to { confirming = PendingDelete.All }).takeIf { overview.all.count > 0 }))
            }
            if (items.isEmpty() && overview.others.isEmpty()) item(key = "empty") { DownloadsEmpty(if (offline) null else browse) }
            sections.forEach { section ->
                section.title?.let { title -> item(key = section.key) { ProfileHeader(title, section.share) } }
                downloadGroupRows(section, deleteSeries = { series, focused -> confirming = PendingDelete.Series(section.key, series.key, focused) }) { item ->
                    if (section.owner == null) DownloadRow(item, actions, settings, now, showDetails, offline = offline, missing = missingSubtitlesLine(item, preferences))
                    else OtherDownloadRow(item, settings, now, deleteFocus) { focused -> confirming = PendingDelete.One(item.id, focused) }
                }
            }
            overview.otherServers?.let { share -> item(key = "servers") { OtherServersRow(share) { confirming = PendingDelete.OtherServers } } }
            item(key = "end") { Spacer(Modifier.pageBottomClearance()) }
        }
        items.firstOrNull { it.id == detailsId }?.let { shown -> DownloadDetailsSheet(shown, actions, offline = offline, missing = missingSubtitlesLine(shown, preferences)) { detailsId = null } }
    }
    when (val pending = confirming) {
        PendingDelete.All -> ConfirmDelete(DELETE_ALL_TITLE, deleteAllBody(overview.all, overview.others.isNotEmpty()), actions.downloads::deleteAll) { confirming = null }
        PendingDelete.OtherServers -> overview.otherServers?.let {
            ConfirmDelete(DELETE_OTHER_SERVERS_TITLE, deleteOtherServersBody(it), actions.downloads::deleteOtherServers) { confirming = null }
        }
        is PendingDelete.One -> overview.others.firstNotNullOfOrNull { owner -> owner.items.find { it.id == pending.id }?.let { owner to it } }?.let { (owner, item) ->
            ConfirmDelete(deleteTitle(downloadName(item)), deleteOthersDownloadBody(owner, item), {
                if (pending.focused) deleteFocus.leaving(listOf(item))
                actions.downloads.delete(item.id)
            }) { confirming = null }
        }
        is PendingDelete.Series -> sections.find { it.key == pending.section }?.let { section ->
            section.groups.filterIsInstance<SeriesDownloads>().find { it.key == pending.series }?.let { series ->
                ConfirmDelete(deleteTitle(series.title), deleteSeriesBody(section.owner, series), {
                    if (pending.focused) deleteFocus.leaving(series.items)
                    actions.deleteSeries(series.items)
                }) { confirming = null }
            }
        }
        null -> Unit
    }
    if (limitDialog) DownloadChoiceDialog("Storage limit", storageLimitChoices(storage), settings.storageLimitBytes,
        { actions.downloads.updateSettings(settings.copy(storageLimitBytes = it)) }) { limitDialog = false }
}

private sealed interface PendingDelete {
    data object All : PendingDelete
    data object OtherServers : PendingDelete
    data class One(val id: String, val focused: Boolean) : PendingDelete
    data class Series(val section: String, val series: String, val focused: Boolean) : PendingDelete
}

private class DeleteFocus {
    var order: List<String> = emptyList()
    var next by mutableStateOf<String?>(null)

    fun leaving(items: List<DownloadItem>) {
        val rows = items.map { order.indexOf(it.id) }.filter { it >= 0 }.ifEmpty { return }
        next = order.getOrNull(rows.max() + 1) ?: order.getOrNull(rows.min() - 1)
    }
}

private fun LazyListScope.downloadGroupRows(section: DownloadSection, deleteSeries: (SeriesDownloads, focused: Boolean) -> Unit, row: @Composable (DownloadItem) -> Unit) {
    section.groups.forEach { group ->
        val key = "${section.key}:${group.key}"
        when (group) {
            is MovieDownload -> item(key = key) { row(group.item) }
            is SeriesDownloads -> {
                item(key = key) { SeriesHeader(group) { focused -> deleteSeries(group, focused) } }
                group.seasons.forEach { (season, episodes) ->
                    item(key = "$key:season:$season") {
                        Text(if (season == 0L) "Specials" else "Season $season", Modifier.padding(top = 4.dp),
                            color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    items(episodes, key = { it.id }) { row(it) }
                }
            }
        }
    }
}

private fun largestGroupIndex(sections: List<DownloadSection>, before: Int): Int {
    val largest = sections.flatMap { it.groups }.maxByOrNull { it.bytes }
    var index = before
    for (section in sections) {
        if (section.title != null) index++
        for (group in section.groups) {
            if (group === largest) return index
            index += when (group) { is MovieDownload -> 1; is SeriesDownloads -> 1 + group.seasons.sumOf { 1 + it.second.size } }
        }
    }
    return index
}

@Composable
private fun ConfirmDelete(title: String, body: String, delete: () -> Unit, close: () -> Unit) {
    InputAlertDialog(onDismissRequest = close, containerColor = Palette.surface, title = { Text(title) }, text = { Text(body) },
        confirmButton = { TextButton({ close(); delete() }) { Text("Delete", color = Palette.danger) } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun DownloadsNotice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String?,
    buttons: List<Pair<String, () -> Unit>>?, dismiss: (() -> Unit)?) {
    PlainSurface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = if (dismiss != null) 4.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).background(Palette.raised, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(18.dp), tint = Palette.text)
            }
            Column(Modifier.weight(1f).padding(top = 7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
                body?.let { Text(it, color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp) }
                if (!buttons.isNullOrEmpty()) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    buttons.forEach { (label, act) -> PillButton(label, act) }
                }
            }
            dismiss?.let { AccessibleIconButton(Lucide.X, "Dismiss", it) }
        }
    }
}

private val PillLabel = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
private val PillInset = 16.dp

@Composable
internal fun pillButtonWidth(label: String, labelStyle: TextStyle = PillLabel): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(labelStyle)
    return with(LocalDensity.current) { measurer.measure(label, style, softWrap = false, maxLines = 1).size.width.toDp() } + PillInset * 2
}

@Composable
internal fun pillLabelFor(labels: List<String>, rowWidth: Dp, gap: Dp): TextStyle {
    val fit = rememberTextFit(PillLabel, maxLines = 1)
    val room = with(LocalDensity.current) { (rowWidth - PillInset * 2 * labels.size - gap * (labels.size - 1)).roundToPx().coerceAtLeast(0) }
    return remember(fit, labels, room) { fit.styleFor(listOf(labels.joinToString("")), Constraints(maxWidth = room)) }
}

@Composable
internal fun PillButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false,
    enabled: Boolean = true, disabledReason: String? = null, labelStyle: TextStyle = PillLabel) {
    Box(modifier.alpha(if (enabled) 1f else .4f).heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp)).background(Palette.raised)
        .then(if (!enabled && disabledReason != null) Modifier.semantics { stateDescription = disabledReason } else Modifier)
        .pointerClickable(enabled = enabled, role = Role.Button, shape = RoundedCornerShape(18.dp), onClick = onClick)
        .padding(horizontal = PillInset), contentAlignment = Alignment.Center) {
        Text(label, style = LocalTextStyle.current.merge(labelStyle), color = if (danger) Palette.danger else Palette.text, maxLines = 1)
    }
}

@Composable
private fun StorageSummary(storage: org.viptv.app.downloads.DownloadStorage, settings: DownloadSettings, phone: Boolean, buttons: List<Pair<String, () -> Unit>>) {
    val accent = Palette.accent
    val pills = @Composable {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons.forEach { (label, act) -> PillButton(label, act) } }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(storageLine(storage, settings), Modifier.weight(1f), color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp)
            if (!phone && buttons.isNotEmpty()) {
                Spacer(Modifier.width(12.dp))
                pills()
            }
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.surface3)) {
            Box(Modifier.fillMaxWidth(storageFraction(storage, settings)).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(accent))
        }
        if (phone && buttons.isNotEmpty()) pills()
    }
}

@Composable
private fun ProfileHeader(title: String, share: DownloadShare) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(shareSummary(share), color = Palette.secondary, fontSize = 13.sp)
    }
}

@Composable
private fun OtherServersRow(share: DownloadShare, delete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(otherServersLine(share), Modifier.weight(1f), color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp)
        PillButton("Delete", delete)
    }
}

@Composable
private fun SeriesHeader(group: SeriesDownloads, delete: (focused: Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(group.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(groupSummary(group), color = Palette.secondary, fontSize = 13.sp)
        }
        PillButton("Delete", { delete(focused) }, Modifier.onFocusChanged { focused = it.hasFocus }
            .semantics { contentDescription = "Delete ${group.title}" })
    }
}

@Composable
internal fun DownloadRow(item: DownloadItem, actions: DownloadActions, settings: DownloadSettings, nowMillis: Long, details: (String) -> Unit,
    offline: Boolean = false, missing: String? = null) {
    val failed = item.state == DownloadState.Failed
    val expiring = item.state == DownloadState.Completed && item.watched && !item.keep && item.expiresAtMillis != null
    val retryReason = retryDisabledReason(offline)
    Column(Modifier.fillMaxWidth()) {
    DownloadSummaryRow(item, settings, nowMillis, Modifier.clip(RoundedCornerShape(12.dp)).pointerClickable(shape = RoundedCornerShape(12.dp)) {
        details(item.id)
    }, missing) {
        DownloadControl(item.card, item, actions, details = { details(item.id) }, offline = offline)
    }
    if (failed || expiring) Column(Modifier.padding(start = 124.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (failed) {
                PillButton("Try again", { actions.retry(item) }, enabled = retryReason == null, disabledReason = retryReason)
                PillButton("Remove", { actions.downloads.delete(item.id) })
            } else PillButton("Keep", { actions.downloads.keep(item.id, true) })
        }
        if (failed && retryReason != null) Text(retryReason, color = Palette.secondary, fontSize = 12.sp, lineHeight = 16.sp)
    }
    }
}

@Composable
private fun OtherDownloadRow(item: DownloadItem, settings: DownloadSettings, nowMillis: Long, focus: DeleteFocus, delete: (focused: Boolean) -> Unit) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focus.next == item.id) {
        if (focus.next == item.id) { requester.requestFocus(); focus.next = null }
    }
    DownloadSummaryRow(item, settings, nowMillis) {
        PillButton("Delete", { delete(focused) },
            Modifier.focusRequester(requester).onFocusChanged { focused = it.hasFocus }
                .semantics { contentDescription = "Delete ${episodeLabel(item.card)}" })
    }
}

@Composable
private fun DownloadSummaryRow(item: DownloadItem, settings: DownloadSettings, nowMillis: Long, modifier: Modifier = Modifier, missing: String? = null,
    trailing: @Composable () -> Unit) {
    val failed = item.state == DownloadState.Failed
    Row(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(112.dp).aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp)).background(Palette.surface)) {
            val art = item.card.landscape ?: item.card.poster
            if (art != null) AsyncImage(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (item.active) item.fraction?.let { fraction ->
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = .25f))) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Palette.accent))
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(episodeLabel(item.card), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            downloadRowStatus(item, settings, nowMillis)?.let { status ->
                Text(status, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (failed || item.state == DownloadState.WaitingForSpace) Palette.danger else Palette.secondary)
            }
            downloadSourceLine(item)?.let { Text(it, fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (failed) item.failure?.let { Text(it, fontSize = 13.sp, color = Palette.secondary, maxLines = 2) }
            else if (item.state == DownloadState.Completed) item.failure?.let { Text(it, fontSize = 13.sp, color = Palette.danger, maxLines = 2) }
            missing?.let { Text(it, fontSize = 13.sp, color = Palette.danger, maxLines = 2) }
        }
        trailing()
    }
}

@Composable
private fun DownloadsEmpty(browse: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 72.dp, horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(64.dp).background(Palette.surface, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Lucide.ArrowDownToLine, null, Modifier.size(28.dp), tint = Palette.secondary)
        }
        Text(DOWNLOADS_EMPTY_TITLE, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(DOWNLOADS_EMPTY_BODY, color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.widthIn(max = 320.dp))
        browse?.let { PillButton("Browse", it, Modifier.padding(top = 8.dp)) }
    }
}

@Composable
internal fun DownloadsEntry(actions: DownloadActions, modifier: Modifier = Modifier) {
    val items by actions.downloads.items.collectAsState()
    val used = items.sumOf { it.bytesDone }
    val done = items.count { it.state == DownloadState.Completed }
    val active = items.count { it.active }
    val summary = when {
        items.isEmpty() -> "Watch without a connection"
        active > 0 -> "$active downloading · ${sizeLabel(used)}"
        else -> "$done downloaded · ${sizeLabel(used)}"
    }
    Surface(onClick = actions.openPage, modifier = modifier, shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Lucide.Download, null, Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(DOWNLOADS_TITLE, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(summary, fontSize = 12.sp, color = Palette.secondary)
            }
            Icon(Lucide.ChevronRight, null, Modifier.size(18.dp), tint = Palette.secondary)
        }
    }
}

