package org.viptv.app.features.settings

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.FocusLazyRow as LazyRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Search
import com.composables.icons.lucide.X
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.LocalTvColumnFocus
import org.viptv.app.components.LocalUnreadAccess
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvChipRowFocus
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.readsInFull
import org.viptv.app.components.TvTextField
import org.viptv.app.components.TvUnreadPart
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvChipRowFocus
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.retryState
import org.viptv.app.components.tvControlAlpha
import org.viptv.app.state.VodMatchForm
import org.viptv.app.state.VodMatchRow
import org.viptv.app.state.VodMatchesState
import org.viptv.app.theme.Palette

@Composable
internal fun TvVodMatchesSettings(state: VodMatchesState, scale: Float, initial: FocusRequester, sidebar: FocusRequester,
    providerChanged: (Long?) -> Unit, typeChanged: (String?) -> Unit, search: (String) -> Unit,
    openForm: (VodMatchRow) -> Unit, loadMore: () -> Unit, retry: () -> Unit,
    closeForm: () -> Unit, changeMetadata: (String) -> Unit, save: () -> Unit, canManage: Boolean = true,
    readOnlyNote: String = vodMatchesReadOnly) {
    var searching by remember { mutableStateOf(false) }
    var wasSearching by remember { mutableStateOf(false) }
    val chips = rememberTvChipRowFocus()
    val searchChip = chips.chip("search")
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    var openedRow by remember { mutableStateOf<String?>(null) }
    var entered by remember { mutableStateOf(false) }
    val retryFocus = remember { FocusRequester() }
    val unreadFocus = remember { FocusRequester() }
    val landing = if (state.rows.isEmpty()) searchChip else initial
    val standIn = rememberTvStandIn(retryState(state.error != null, state.loading), failure = retryFocus) { landing.claim() }
    LaunchedEffect(state.loaded) {
        if (!state.loaded || entered) return@LaunchedEffect
        if (standIn.movedAway) { entered = true; return@LaunchedEffect }
        repeat(3) {
            withFrameNanos { }
            if (landing.requestFocus()) { entered = true; return@LaunchedEffect }
        }
    }
    val lastTitle by rememberUpdatedState(state.rows.lastOrNull()?.vodId)
    var loadingAfter by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.rows.size) {
        val last = loadingAfter ?: return@LaunchedEffect
        val next = state.rows.getOrNull(state.rows.indexOfFirst { it.vodId == last } + 1) ?: return@LaunchedEffect
        loadingAfter = null
        requesters.getOrPut(next.vodId) { FocusRequester() }.claim()
    }
    LaunchedEffect(searching) {
        if (searching) wasSearching = true
        else if (wasSearching) { withFrameNanos { }; runCatching { searchChip.requestFocus() } }
    }
    LaunchedEffect(state.form?.vodId) {
        val form = state.form
        if (form != null) openedRow = form.vodId
        else openedRow?.let { id -> withFrameNanos { }; runCatching { requesters[id]?.requestFocus() } }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvSettingsHeading("VOD matches", scale, subtitle = "Provider titles that still need a metadata match.")
        val open = state.form
        if (open != null) {
            TvVodMatchForm(open, state.saving, state.error, scale, changeMetadata, save, { if (!state.saving) closeForm() }, canManage)
            return@Column
        }
        TvVodMatchFilters(state, scale, chips, sidebar, searching, providerChanged, typeChanged, { searching = true },
            { providerChanged(null); typeChanged(null); search("") })
        val unread = LocalUnreadAccess.current.sources
        TvUnreadPart(unread, scale, requester = if (state.rows.isEmpty()) initial else unreadFocus, left = sidebar) { landing.claim() }
        settingsGateMessage(canManage || unread != null, readOnlyNote, state.error)?.takeUnless { it.failure }?.let {
            Text(it.text, color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        }
        val retryShown = state.error != null || standIn.waiting && !state.waiting
        val underChips = unread?.asked != true && !retryShown
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(60.dp * scale)) {
            // Inside the list its own focus search moves through every row: the page's TvFocusColumn clamp only knows composed rows and stops Down at the last visible one.
            CompositionLocalProvider(LocalTvColumnFocus provides null) {
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), tvScale = scale,
                    contentPadding = PaddingValues(bottom = 72.dp * scale),
                    verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                    if (state.waiting) item(key = "loading") {
                        ListRowSkeleton(rows = 6, gap = 12.dp * scale, scale = scale, card = SkeletonCard(12.dp * scale,
                            PaddingValues(horizontal = 24.dp * scale), height = 112.dp * scale, color = Color(0xFF191919)), remote = standIn.placeholder)
                    } else if (state.loading) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (retryShown) {
                        item(key = "error") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
                                state.error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp) }
                                TvAction(standIn.watch().heightIn(min = 64.dp * scale), scale, requester = retryFocus, activate = { if (!state.loading) retry() },
                                    contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                                    Text(if (standIn.waiting) "Loading…" else "Retry", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    if (state.loaded && !state.loading && state.rows.isEmpty() && state.error == null) {
                        item(key = "empty") {
                            Text(if (state.filtered) "No matching titles. Change the filters or search." else "No unmatched titles.",
                                Modifier.padding(horizontal = 24.dp * scale), color = Palette.secondary, fontSize = (22 * scale).sp)
                        }
                    }
                    itemsIndexed(state.rows, key = { _, row -> row.vodId }) { index, row ->
                        val requester = requesters.getOrPut(row.vodId) {
                            if (index == 0) initial else FocusRequester()
                        }
                        var focused by remember { mutableStateOf(false) }
                        TvAction(Modifier.fillMaxWidth().heightIn(min = 112.dp * scale)
                            .focusProperties { left = sidebar; if (index == 0 && underChips) up = chips.aboveName() }
                            .semantics { if (!canManage) disabled() },
                            scale, requester = requester, ring = false, enabled = !state.saving, keepFocus = true, background = Color(0xFF191919),
                            arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale),
                            onFocusedChanged = { focused = it }, activate = { if (canManage) openForm(row) }) { tint ->
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                                Text(row.name, Modifier.readsInFull(focused), color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(state.providerName(row.providerId), vodMatchTypeLabel(row.type),
                                    row.year?.toString()).joinToString(" · "), Modifier.readsInFull(focused), color = tint.copy(alpha = 0.7f),
                                    fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                                Text(row.metadataId?.let { "Matched · $it" } ?: "No metadata match",
                                    Modifier.readsInFull(focused), color = tint.copy(alpha = 0.7f), fontSize = (20 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (row.metadataId != null) "Edit match" else "Match title",
                                    color = tint.copy(alpha = tvControlAlpha(canManage, focused)),
                                    fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    if (state.nextCursor != null) {
                        item(key = "more") {
                            TvAction(Modifier.fillMaxWidth().heightIn(min = 80.dp * scale), scale, enabled = !state.loading, keepFocus = true,
                                background = Color(0xFF191919), onFocusedChanged = { if (!it && loadingAfter == lastTitle) loadingAfter = null },
                                activate = { loadingAfter = lastTitle; loadMore() }) { tint ->
                                Text("Load more titles", color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            if (searching) TvVodMatchSearchPanel(state.query, search, scale, finish = { searching = false })
        }
    }
}

@Composable
private fun TvVodMatchFilters(state: VodMatchesState, scale: Float, chips: TvChipRowFocus, sidebar: FocusRequester, searching: Boolean,
    providerChanged: (Long?) -> Unit, typeChanged: (String?) -> Unit, startSearch: () -> Unit, clear: () -> Unit) {
    LazyRow(state = chips.state, horizontalArrangement = Arrangement.spacedBy(12.dp * scale), tvScale = scale) {
        item(key = "search") {
            TvVodMatchChip("Search", Lucide.Search, searching || state.query.isNotBlank(), scale, chips.chip("search"), left = sidebar, activate = startSearch)
        }
        item(key = "all") {
            TvVodMatchChip("All providers", null, state.providerId == null, scale, chips.chip("all")) { providerChanged(null) }
        }
        state.providers.forEach { provider ->
            val key = "provider:${provider.id}"
            item(key = key) {
                TvVodMatchChip(provider.name, null, state.providerId == provider.id, scale, chips.chip(key)) {
                    providerChanged(if (state.providerId == provider.id) null else provider.id)
                }
            }
        }
        item(key = "movies") {
            TvVodMatchChip("Movies", null, state.type == "movie", scale, chips.chip("movies")) {
                typeChanged(if (state.type == "movie") null else "movie")
            }
        }
        item(key = "series") {
            TvVodMatchChip("Series", null, state.type == "series", scale, chips.chip("series")) {
                typeChanged(if (state.type == "series") null else "series")
            }
        }
        if (state.filtered) item(key = "clear") { TvVodMatchChip("Clear", Lucide.X, false, scale, chips.chip("clear"), activate = clear) }
    }
}

@Composable
private fun TvVodMatchChip(label: String, icon: ImageVector?, selected: Boolean, scale: Float,
    requester: FocusRequester, left: FocusRequester? = null, activate: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    TvAction(Modifier.heightIn(min = 56.dp * scale), scale, requester = requester, left = left, ring = false, cornerRadius = 28.dp * scale,
        background = if (selected) Palette.text.copy(alpha = 0.22f) else Color(0xFF191919),
        contentPadding = PaddingValues(horizontal = 22.dp * scale), onFocusedChanged = { focused = it }, activate = activate) { tint ->
        if (icon != null) { Icon(icon, null, Modifier.size(22.dp * scale), tint); Spacer(Modifier.width(10.dp * scale)) }
        Text(label, Modifier.readsInFull(focused), color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun TvVodMatchSearchPanel(query: String, queryChange: (String) -> Unit, scale: Float, finish: () -> Unit) {
    Column(Modifier.width(520.dp * scale).imePadding().background(Color(0xFF191919), RoundedCornerShape(18.dp * scale))
        .padding(horizontal = 24.dp * scale, vertical = 24.dp * scale), verticalArrangement = Arrangement.spacedBy(14.dp * scale)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Search titles", Modifier.weight(1f), fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
            TvAction(Modifier.heightIn(min = 56.dp * scale), scale, contentPadding = PaddingValues(horizontal = 22.dp * scale),
                activate = finish) { tint ->
                Text("Done", color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        TvTextField(query, queryChange, scale, Modifier.fillMaxWidth(), placeholder = "Type part of a title",
            imeAction = ImeAction.Done, submit = finish, focusOnEnter = true, onEscape = finish, valueMayLag = true, fieldLimit = VodMatchesSearchField)
    }
}

@Composable
private fun TvVodMatchForm(form: VodMatchForm, saving: Boolean, error: String?, scale: Float,
    change: (String) -> Unit, save: () -> Unit, cancel: () -> Unit, canManage: Boolean = true) {
    val field = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().imePadding().closesOnBack { if (!saving) cancel() }, verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
        Text(if (form.metadataId.isBlank()) "Match title" else "Edit match", fontSize = (44 * scale).sp,
            lineHeight = (52 * scale).sp, letterSpacing = (-0.88f * scale).sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(form.name, Modifier.readsInFull(true), fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(vodMatchTypeLabel(form.type), form.providerName).joinToString(" · "),
            fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary)
        Spacer(Modifier.height(6.dp * scale))
        TvTextField(form.metadataId, change, scale, Modifier.width(1060.dp * scale),
            label = "Metadata ID", placeholder = "tt0111161", enabled = !saving && canManage, requester = field, focusOnEnter = true, valueMayLag = true,
            fieldLimit = VodMatchMetadataField)
        Spacer(Modifier.height(6.dp * scale))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            TvAction(Modifier.widthIn(min = 300.dp * scale).heightIn(min = 72.dp * scale), scale, primary = true,
                enabled = form.metadataId.isNotBlank() && !saving && canManage, activate = save) { tint ->
                Text(if (saving) "Saving…" else "Save match", color = tint, fontSize = (26 * scale).sp,
                    lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
            }
            TvAction(Modifier.widthIn(min = 220.dp * scale).heightIn(min = 72.dp * scale), scale, enabled = !saving, activate = cancel) { tint ->
                Text("Cancel", color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp) }
    }
}
