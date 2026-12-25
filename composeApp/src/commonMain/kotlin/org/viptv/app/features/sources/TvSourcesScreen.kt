package org.viptv.app.features.sources

import org.viptv.app.components.withFrameTimeoutOrNull
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.composables.icons.lucide.*
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.ScrollEdge
import org.viptv.app.components.scrollEdgeFade
import org.viptv.app.components.tvRingReach
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFailureMessage
import org.viptv.app.components.TvLoadFailure
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourceProducerOutcome
import org.viptv.app.downloads.DownloadItem
import org.viptv.app.components.rememberTvDrawerMotion
import org.viptv.app.components.rememberTvLoadingShimmer
import org.viptv.app.components.TvStandInTile
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.retryState
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.state.OpenFailure
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*
import org.viptv.app.components.dismissScrim

@androidx.compose.runtime.Immutable
internal data class TvSourceInfo(val quality: String? = null, val format: String? = null, val addon: String? = null)

@Composable
internal fun TvSourcesScreen(title: Card?, sources: List<SourceCandidate>, busy: Boolean, error: String?,
    choose: (SourceCandidate) -> Unit, back: () -> Unit, info: Map<String, TvSourceInfo> = emptyMap(),
    detail: DetailSnapshot? = null, loadingMore: Boolean = false, selectedSource: String? = null, torrentOnlyProviders: Int = 0,
    checkedAddons: Int = 0, checkedProviders: Int = 0, checkAgain: () -> Unit = {}, manageAddons: () -> Unit = {},
    debridHelp: () -> Unit = {}, openingStage: String? = null, groups: SourceGroups = SourceGroups(),
    producers: List<SourceProducerOutcome> = emptyList(), banner: String? = null, failed: List<String> = emptyList(),
    opening: Boolean = false, retry: () -> Unit = {}, configureSource: (String) -> Unit = {}, openFailure: OpenFailure? = null,
    playingSource: String? = null, downloadedSources: Map<String, DownloadItem> = emptyMap()) {
    val motion = rememberTvDrawerMotion(back)
    org.viptv.app.components.InputPopup(onDismissRequest = motion.dismiss, properties = PopupProperties(focusable = true)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = maxWidth / 1920.dp
            val rowFocus = remember { mutableMapOf<String, FocusRequester>() }
            var focusedSource by remember { mutableStateOf<String?>(null) }
            var details by remember { mutableStateOf<SourceCandidate?>(null) }
            var detailsRow by remember { mutableStateOf<FocusRequester?>(null) }
            var navigated by remember { mutableStateOf(false) }
            val headerHeight = remember { SourceHeaderHeight() }
            val listState = rememberPageListState()
            val emptyScroll = rememberScrollState()
            val filterFocus = remember { FocusRequester() }
            var quality by remember { mutableStateOf<String?>(null) }
            var provider by remember { mutableStateOf<String?>(null) }
            var hiddenAddons by remember { mutableStateOf(emptySet<String>()) }
            val offered = remember(sources, hiddenAddons) { sources.filter { it.provider_id !in hiddenAddons } }
            val visible = remember(offered, info, quality, provider) { offered.filter { (quality == null || info[it.id]?.quality == quality) && (provider == null || it.sourceFilterId() == provider) } }
            val producer = sourceProducerFor(producers, provider)
            val pending = loadingMore && !opening
            val notice = sourceProducerNotice(producer, discoveryPending = pending, hasRows = visible.isNotEmpty())
                ?: sourceIntegrationProducerNotice(producers).takeIf { visible.isEmpty() && error == null && provider == null }
            LaunchedEffect(offered) {
                val id = provider ?: return@LaunchedEffect
                if (offered.none { it.sourceFilterId() == id }) provider = null
            }
            val rows = remember(visible, groups, failed, downloadedSources) { sourceListRows(visible, groups, failed, downloadedSources) }
            val firstRowFocus = rows.firstOrNull()?.key?.let { rowFocus.getOrPut(it) { FocusRequester() } }
            val finding = loadingMore || busy && sources.isEmpty()
            val shimmer = if (finding) rememberTvLoadingShimmer(scale) else Modifier
            val torrentOnly = !busy && !loadingMore && error == null && sources.isEmpty() && torrentOnlyProviders > 0
            val noSources = !busy && !loadingMore && error == null && sources.isEmpty() && torrentOnlyProviders == 0
            val emptyState = noSources || torrentOnly
            val stateFocus = remember { FocusRequester() }
            val failure = openFailure?.takeIf { shown -> sources.any { it.id == shown.sourceId } }
            val failureNext = failure?.let { nextSourceAfter(rows, it.sourceId, failed) }
            val failureFocus = remember { FocusRequester() }
            LaunchedEffect(failure) {
                if (failure == null) return@LaunchedEffect
                withFrameTimeoutOrNull(1500) { while (!failureFocus.requestPlacedFocus()) withFrameNanos { } }
            }
            suspend fun landOnSource() {
                val target = rows.firstOrNull { it.source.matchesSourceKey(selectedSource) }
                    ?: rows.firstOrNull { it.source.id !in failed } ?: rows.firstOrNull() ?: return
                val index = rows.indexOfFirst { it.key == target.key } + if (error != null) 1 else 0
                val shown = listState.layoutInfo.visibleItemsInfo.any {
                    it.key == target.key && it.offset >= listState.layoutInfo.viewportStartOffset &&
                        it.offset + it.size <= listState.layoutInfo.viewportEndOffset
                }
                // scrollToItem remeasures now and throws while this frame's composition is still applying.
                if (!shown) listState.requestScrollToItem(index)
                withFrameTimeoutOrNull(1500) {
                    while (true) {
                        val requester = rowFocus[target.key]
                        if (requester != null && requester.requestPlacedFocus()) break
                        withFrameNanos { }
                    }
                }
            }
            LaunchedEffect(rows.firstOrNull()?.key, error, failed) {
                if (!navigated && failure == null) landOnSource()
            }
            val loadFailureFocus = remember { FocusRequester() }
            val standIn = rememberTvStandIn(retryState(error != null && visible.isEmpty(), finding && rows.isEmpty()), failure = loadFailureFocus) {
                if (rows.isNotEmpty()) landOnSource() else if (!emptyState) filterFocus.claim()
            }
            LaunchedEffect(noSources, torrentOnly) {
                if (!noSources && !torrentOnly) return@LaunchedEffect
                withFrameNanos { }
                stateFocus.requestFocus()
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = motion.progress.value }.background(Color.Black.copy(alpha = 0.55f))
                .focusProperties { canFocus = false }.dismissScrim(remember { MutableInteractionSource() }, motion.dismiss))
            Column(Modifier.align(Alignment.CenterEnd).width(820.dp * scale).fillMaxHeight()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key in DIRECTION_KEYS) navigated = true
                    false
                }
                .graphicsLayer { translationX = size.width * (1f - motion.progress.value) }.background(TvSourcePanel)
                .semantics { paneTitle = "Choose a source" }
                .then(if (emptyState) Modifier.verticalScroll(emptyScroll) else Modifier)
                .padding(start = 64.dp * scale, end = 96.dp * scale, top = 72.dp * scale)) {
                Text("Choose a source", fontSize = (44 * scale).sp, lineHeight = (53 * scale).sp, letterSpacing = (-0.88f * scale).sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp * scale))
                val status = tvSourcesStatus(sources, opening, busy, loadingMore, openingStage)
                val summary = status ?: when {
                    torrentOnly -> sourcesTorrentHeading(torrentOnlyProviders)
                    noSources -> sourcesCheckedLine(checkedAddons, checkedProviders)
                    else -> sourceSummary(offered)
                }
                Text(listOfNotNull(sourceHeading(title, detail), summary?.replace("add-ons", "add\u2011ons")).joinToString(" · "),
                    fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary)
                if (failure != null) {
                    Spacer(Modifier.height(18.dp * scale))
                    SourceOpenFailureCard(failure.message, failureNext?.let { next -> { if (!busy) choose(next) } }, television = true, scale = scale,
                        requester = failureFocus)
                } else banner?.let { Spacer(Modifier.height(18.dp * scale)); SourceFallbackBanner(it, (24 * scale).sp, Modifier.fillMaxWidth()) }
                Spacer(Modifier.height(22.dp * scale))
                if (emptyState) {
                    if (noSources) Spacer(Modifier.height(80.dp * scale))
                    if (torrentOnly) TvSourcesTorrentPanel(torrentOnlyProviders, scale, debridHelp, motion.dismiss, stateFocus)
                    else TvSourcesEmptyPanel(sourceHeading(title, detail), checkedAddons, checkedProviders, scale,
                        checkAgain, manageAddons, stateFocus)
                    Spacer(Modifier.height(40.dp * scale))
                } else {
                    Box(Modifier.focusGroup().focusRequester(filterFocus)) {
                        CompositionLocalProvider(LocalTvScale provides scale) {
                            SourceFilters(offered, quality, provider,
                                { quality = it; navigated = true }, { provider = it; navigated = true },
                                Modifier.fillMaxWidth(), gutter = 0.dp, down = firstRowFocus)
                        }
                    }
                    Spacer(Modifier.height(20.dp * scale))

                    // The list needs a trailing inset of the footer's height, else the status line draws over its last source.
                    KeepSourceListPosition(listState, rows, focusedSource.takeIf { navigated }, headerHeight,
                        leading = (if (error != null) 1 else 0) + (if (notice != null) 1 else 0))
                    LazyColumn(Modifier.weight(1f).scrollEdgeFade(ScrollEdge.Bottom, fade = 120.dp * scale, color = TvSourcePanel,
                        beyond = tvRingReach(scale)) { listState.canScrollForward },
                        state = listState, tvScale = scale, verticalArrangement = Arrangement.spacedBy(8.dp * scale),
                        contentPadding = PaddingValues(bottom = 56.dp * scale)) {
                        error?.let {
                            item(key = "error") {
                                if (visible.isEmpty()) TvLoadFailure(it, retry, scale, standIn.watch(), title = "Couldn’t load sources", icon = Lucide.CloudOff, requester = loadFailureFocus)
                                else TvFailureMessage(it, scale)
                            }
                        }
                        notice?.let { message ->
                            item(key = "producer") {
                                Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.secondary, fontSize = (22 * scale).sp)
                            }
                        }
                        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                            val source = row.source
                            TvSourceRow(source, info[source.id], scale, rowFocus.getOrPut(row.key) { FocusRequester() }, true, { if (!busy) choose(it) },
                                up = if (index == 0) filterFocus else null, focusedSource = { focusedSource = row.key },
                                selected = source.matchesSourceKey(selectedSource),
                                header = row.header, bestMatch = row.bestMatch, didntStart = row.didntStart, headerMeasured = { headerHeight.pixels = it },
                                details = { shown ->
                                    detailsRow = rowFocus[row.key].takeIf { focusedSource == row.key }
                                    details = shown
                                },
                                menu = source.rowMenu(producers, configureSource) { provider = null; hiddenAddons = hiddenAddons + source.provider_id },
                                playing = source.matchesSourceKey(playingSource), download = row.download)
                        }
                        if (finding) items(3) { index ->
                            val row = Modifier.fillMaxWidth().height(tvSourceRowHeight(scale)).clip(RoundedCornerShape(14.dp * scale)).then(shimmer)
                            val remote = standIn.placeholder.takeIf { index == 0 }
                            if (remote != null) TvStandInTile(remote.then(row).focusProperties { up = filterFocus }, scale, 14.dp * scale, "Loading source")
                            else Box(row.semantics { contentDescription = "Loading source" })
                        }
                        if (!busy && !loadingMore && visible.isEmpty() && error == null && sources.isNotEmpty() && notice == null) item {
                            Text("No sources match these filters.", color = Palette.secondary, fontSize = (22 * scale).sp)
                        }
                    }

                    if (status != null) Row(Modifier.padding(top = 12.dp * scale, bottom = 40.dp * scale).semantics { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp * scale)) {
                        CircularProgressIndicator(Modifier.size(20.dp * scale), color = Palette.secondary, strokeWidth = 2.dp * scale)
                        Text(status, color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)
                    }
                }
            }
            details?.let { shown ->
                SourceDetailsPanel(shown, television = true, scale = scale, dismiss = {
                    val back = detailsRow
                    details = null; detailsRow = null
                    back?.requestPlacedFocus()
                })
            }
        }
    }
}

private val TvSourcePanel = Color(0xFF161618)

private val DIRECTION_KEYS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

internal fun tvSourcesStatus(sources: List<SourceCandidate>, opening: Boolean, busy: Boolean, loadingMore: Boolean,
    openingStage: String?): String? = when {
    opening -> openingStage ?: "Opening stream…"
    busy && sources.isEmpty() -> "Finding sources"
    busy -> openingStage ?: "Opening stream…"
    loadingMore && sources.isEmpty() -> "Finding sources"
    loadingMore -> "Still checking sources"
    else -> null
}

private fun Int.counted(one: String, many: String): String = "$this ${if (this == 1) one else many}"

internal fun sourcesCheckedLine(addons: Int, providers: Int): String? = when {
    addons > 0 && providers > 0 -> "checked ${addons.counted("add-on", "add-ons")} and ${providers.counted("provider", "providers")}"
    providers > 0 -> "checked ${providers.counted("provider", "providers")}"
    addons > 0 -> "checked ${addons.counted("add-on", "add-ons")}"
    else -> null
}

internal fun sourcesTorrentHeading(providers: Int): String = "${providers.counted("result", "results")} this TV can’t play"

internal fun sourcesEmptyExplanation(titleName: String?, addons: Int, providers: Int): String {
    val checked = when {
        addons > 0 && providers > 0 -> "None of your ${addons.counted("add-on", "add-ons")} or ${providers.counted("provider", "providers")}"
        providers > 0 -> "None of your ${providers.counted("provider", "providers")}"
        addons > 0 -> "None of your ${addons.counted("add-on", "add-ons")}"
        else -> "None of your add-ons or providers"
    }
    val subject = titleName?.takeIf { it.isNotBlank() } ?: "this title"
    return "$checked has $subject right now. New releases often appear within a few days."
}

internal fun sourcesTorrentExplanation(providers: Int): String =
    "${providers.counted("provider returned", "providers returned")} torrent links this device cannot stream directly. Add a debrid service (for example TorBox) to play them, or try another title."

@Composable
internal fun TvSourcesEmptyPanel(titleName: String?, addons: Int, providers: Int, scale: Float,
    checkAgain: () -> Unit, manageAddons: () -> Unit, requester: FocusRequester) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
        Box(Modifier.size(88.dp * scale).clip(CircleShape).background(Palette.text.copy(alpha = .1f)), contentAlignment = Alignment.Center) {
            Icon(Lucide.Search, null, Modifier.size(42.dp * scale), Palette.text)
        }
        Text("No sources yet", fontSize = (40 * scale).sp, lineHeight = (46 * scale).sp,
            letterSpacing = (-0.8f * scale).sp, fontWeight = FontWeight.Bold)
        Text(sourcesEmptyExplanation(titleName, addons, providers), fontSize = (26 * scale).sp,
            lineHeight = (38 * scale).sp, color = Palette.secondary)
        FlowRow(Modifier.padding(top = 12.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
            verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            TvAction(Modifier.widthIn(min = 280.dp * scale).heightIn(min = 72.dp * scale), scale, requester = requester, activate = checkAgain,
                contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                Icon(Lucide.RefreshCw, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                Text("Check again", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
            }
            TvAction(Modifier.widthIn(min = 300.dp * scale).heightIn(min = 72.dp * scale), scale, activate = manageAddons,
                contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                Icon(Lucide.Puzzle, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                Text("Manage add-ons", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun TvSourcesTorrentPanel(providers: Int, scale: Float, debridHelp: () -> Unit, dismiss: () -> Unit,
    requester: FocusRequester) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp * scale)).background(Palette.text.copy(alpha = .07f))
        .semantics { liveRegion = LiveRegionMode.Polite }
        .padding(horizontal = 28.dp * scale, vertical = 26.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(20.dp * scale), verticalAlignment = Alignment.Top) {
        Icon(Lucide.Info, null, Modifier.padding(top = 2.dp * scale).size(32.dp * scale), Palette.text)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            Text(sourcesTorrentExplanation(providers), fontSize = (26 * scale).sp,
                lineHeight = (38 * scale).sp, color = Palette.text)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp * scale), verticalArrangement = Arrangement.spacedBy(14.dp * scale)) {
                TvAction(Modifier.widthIn(min = 400.dp * scale).heightIn(min = 72.dp * scale), scale, requester = requester, activate = debridHelp,
                    contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                    Icon(Lucide.Info, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                    Text("What’s a debrid service?", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                }
                TvAction(Modifier.widthIn(min = 180.dp * scale).heightIn(min = 72.dp * scale), scale, activate = dismiss,
                    contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                    Text("Back", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
