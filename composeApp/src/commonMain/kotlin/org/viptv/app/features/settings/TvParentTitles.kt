package org.viptv.app.features.settings

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.FieldLimit
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.ServerMessages
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvTextField
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.retryState
import org.viptv.app.components.scrollsAsOne
import org.viptv.app.components.tvListItem
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.FocusLazyColumn as LazyColumn

private val TitlesSearchField = FieldLimit(maxLength = PARENT_TITLES_QUERY_LIMIT)

@Composable
internal fun TvParentTitles(state: ParentTitlesState, busy: Boolean, saving: Boolean, error: String?, query: String,
    queryChange: (String) -> Unit, pageFocus: ParentTitlesFocusState, blocks: Boolean, back: () -> Unit, backLabel: String,
    search: (String) -> Unit, refresh: (Boolean) -> Unit, refreshBlocked: (Boolean) -> Unit, retry: () -> Unit,
    choose: (TitleChoice) -> Unit, first: FocusRequester?, sidebar: FocusRequester?, scale: Float) {
    val approved = remember(state.approved) { state.approved.distinctBy(::approvedTitleKey) }
    val blocked = remember(state.blocked) { state.blocked.distinctBy { it.type to it.id } }
    val retryRow = remember { FocusRequester() }
    val savedTop = remember { FocusRequester() }
    val standIn = rememberTvStandIn(retryState(!state.loaded, busy), page = state.profile, failure = retryRow) { savedTop.claim() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvSettingsHeading(parentTitlesHeading(blocks), scale, "For ${state.profileName}")
        when {
            error != null -> TvTitlesNote(error, scale, Palette.danger)
            busy && state.loaded -> TvTitlesNote(if (saving) "Saving…" else "Loading titles…", scale)
            state.notice != null -> TvTitlesNote(state.notice, scale)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().staysInTheList(), tvScale = scale, contentPadding = PaddingValues(bottom = 72.dp * scale),
            verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            item(key = "back") {
                Box(Modifier.otherFocus(pageFocus)) { TvSettingsRow(backLabel, scale = scale, rowHeight = 80, requester = first, left = sidebar, activate = back) }
            }
            item(key = "intro") { TvTitlesNote(parentTitlesIntro(blocks), scale) }
            item(key = "search") { TvTitlesSearch(query, queryChange, busy, search, pageFocus, sidebar, scale) }
            if (state.searched && state.rows.isEmpty()) item(key = "unsearchable") {
                TvTitlesNote("No searchable integrations are available for this profile.", scale)
            }
            state.rows.forEach { row ->
                if (row.items.isEmpty()) item { TvResultsHeading(row, scale) }
                itemsIndexed(row.items) { index, item ->
                    TvTitlesBlock(scale) {
                        if (index == 0) TvResultsHeading(row, scale)
                        TvTitleResult(state, row, item, busy, blocks, pageFocus, choose, sidebar, scale)
                    }
                }
            }
            when {
                state.loaded -> {
                    item(key = "approved") {
                        TvTitlesBlock(scale) {
                            TvTitlesSection("Approved titles", scale)
                            TvTitlesRow(0, "Refresh approved titles", pageFocus, sidebar, scale, savedTop) { if (!busy) refresh(false) }
                            if (approved.isEmpty()) TvTitlesNote("No titles have been approved for ${state.profileName}.", scale)
                        }
                    }
                    titleRows(approved, 1, { "approved:${approvedTitleKey(it)}" }) { index, title ->
                        TvTitlesRow(index, title.name ?: title.id, pageFocus, sidebar, scale, subtitle = parentTitleKind(title.type),
                            value = "Remove approval") { if (!busy) choose(title.removal()) }
                    }
                    if (state.nextOffset != null) item(key = "approved-more") {
                        TvTitlesRow(approved.size + 1, "Load more approvals", pageFocus, sidebar, scale) { if (!busy) refresh(true) }
                    }
                    if (blocks) {
                        val offset = approved.size + 2
                        item(key = "blocked") {
                            TvTitlesBlock(scale) {
                                TvTitlesSection("Blocked titles", scale)
                                TvTitlesNote("Blocked titles stay hidden for ${state.profileName}, even when they are approved.", scale)
                                TvTitlesRow(offset, "Refresh blocked titles", pageFocus, sidebar, scale) { if (!busy) refreshBlocked(false) }
                                if (state.blockedLoaded && blocked.isEmpty()) TvTitlesNote("No titles are blocked for ${state.profileName}.", scale)
                            }
                        }
                        titleRows(blocked, offset + 1, { "blocked:${it.type}:${it.id}" }) { index, title ->
                            TvTitlesRow(index, title.name ?: title.id, pageFocus, sidebar, scale, subtitle = parentTitleKind(title.type),
                                value = "Unblock title") { if (!busy) choose(title.unblocking()) }
                        }
                        if (state.blockedNextOffset != null) item(key = "blocked-more") {
                            TvTitlesRow(offset + blocked.size + 1, "Load more blocked titles", pageFocus, sidebar, scale) { if (!busy) refreshBlocked(true) }
                        }
                    }
                }
                busy -> item(key = "loading") {
                    ListRowSkeleton(rows = 5, gap = 12.dp * scale, scale = scale, card = SkeletonCard(14.dp * scale,
                        PaddingValues(horizontal = 28.dp * scale), height = 96.dp * scale, color = TvSettingsRowFill), remote = standIn.placeholder)
                }
                else -> item(key = "failed") {
                    Box(standIn.watch().otherFocus(pageFocus)) {
                        TvSettingsRow("Retry", scale = scale, rowHeight = 80, requester = retryRow, left = sidebar) { if (!busy) retry() }
                    }
                }
            }
        }
    }
}

private fun Modifier.staysInTheList(): Modifier = focusProperties {
    onExit = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange() }
}.focusGroup()

private fun Modifier.otherFocus(pageFocus: ParentTitlesFocusState): Modifier = onFocusChanged { pageFocus.changed(OtherFocusKey, it.hasFocus) }

private fun <T> LazyListScope.titleRows(titles: List<T>, offset: Int, key: (T) -> String, row: @Composable LazyItemScope.(Int, T) -> Unit) =
    itemsIndexed(titles, key = { _, title -> key(title) }) { index, title -> row(offset + index, title) }

@Composable
private fun TvTitlesBlock(scale: Float, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().scrollsAsOne(), verticalArrangement = Arrangement.spacedBy(12.dp * scale), content = content)

@Composable
private fun TvTitlesNote(text: String, scale: Float, color: Color = Palette.secondary) =
    Text(text, color = color, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)

@Composable
private fun TvTitlesSection(title: String, scale: Float) =
    Text(title, Modifier.padding(top = 12.dp * scale), color = Palette.text, fontSize = (30 * scale).sp, lineHeight = (38 * scale).sp)

@Composable
private fun TvResultsHeading(row: ParentTitleRow, scale: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
        TvTitlesSection(row.title, scale)
        row.message?.let { TvTitlesNote(ServerMessages.human(it, ServerMessages.PARENT_ROW), scale) }
        if (row.items.isEmpty()) TvTitlesNote(parentTitlesNoResults(row), scale)
    }
}

@Composable
private fun TvTitlesRow(index: Int, label: String, pageFocus: ParentTitlesFocusState, sidebar: FocusRequester?, scale: Float,
    requester: FocusRequester? = null, subtitle: String? = null, value: String? = null, activate: () -> Unit) {
    Box(Modifier.tvListItem(index).otherFocus(pageFocus)) {
        TvSettingsRow(label, subtitle, scale, value, requester = requester, left = sidebar, rowHeight = if (subtitle == null) 80 else 96, activate = activate)
    }
}

@Composable
private fun TvTitlesSearch(query: String, queryChange: (String) -> Unit, busy: Boolean, search: (String) -> Unit,
    pageFocus: ParentTitlesFocusState, sidebar: FocusRequester?, scale: Float) {
    val ready = query.isNotBlank()
    val submit = { if (ready && !busy) search(query) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
        TvTextField(query, queryChange, scale, Modifier.fillMaxWidth().focusProperties { sidebar?.let { left = it } }, label = "Search titles",
            enabled = !busy, keepFocus = true, imeAction = ImeAction.Search, submit = submit, requester = pageFocus.search,
            onFocusChanged = { pageFocus.changed(SearchFocusKey, it) }, fieldLimit = TitlesSearchField)
        TvTitlesAction("Search titles", scale, enabled = ready && !busy, keepFocus = ready, left = sidebar,
            modifier = Modifier.otherFocus(pageFocus), activate = submit)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvTitleResult(state: ParentTitlesState, row: ParentTitleRow, item: ParentTitleItem, busy: Boolean, blocks: Boolean,
    pageFocus: ParentTitlesFocusState, choose: (TitleChoice) -> Unit, sidebar: FocusRequester?, scale: Float) {
    val result = rememberParentTitleResult(state, row, item, busy, pageFocus)
    val message = item.message?.let { ServerMessages.human(it, ServerMessages.PARENT_TITLE) }
    val offersBlock = blocks && result.blockable && !result.blocked
    TvSettingsActionsRow(result.card.title, listOfNotNull(parentTitleKind(result.card.identity.kind), message).joinToString(" · "), scale) {
        FlowRow(Modifier.onFocusChanged { pageFocus.changed(result.key, it.hasFocus) },
            horizontalArrangement = Arrangement.spacedBy(20.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale),
            itemVerticalAlignment = Alignment.CenterVertically) {
            TvTitlesAction(if (result.approved) "Approved" else "Approve title", scale, enabled = result.approveEnabled,
                keepFocus = item.approval_supported || !offersBlock, requester = result.approveFocus, left = sidebar) { choose(result.approval()) }
            if (blocks && result.blockable) {
                if (result.blocked) Text(result.blockLabel, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp,
                    fontWeight = FontWeight.Medium)
                else TvTitlesAction(result.blockLabel, scale, enabled = result.blockEnabled, keepFocus = true, requester = result.blockFocus,
                    left = sidebar.takeUnless { item.approval_supported }) { choose(result.block()) }
            }
        }
    }
}

@Composable
private fun TvTitlesAction(label: String, scale: Float, enabled: Boolean, keepFocus: Boolean, modifier: Modifier = Modifier,
    requester: FocusRequester? = null, left: FocusRequester? = null, activate: () -> Unit) {
    TvAction(modifier.heightIn(min = 64.dp * scale), scale, requester = requester, enabled = enabled, keepFocus = keepFocus, left = left,
        activate = activate) { tint ->
        Text(label, color = tint, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.SemiBold)
    }
}
