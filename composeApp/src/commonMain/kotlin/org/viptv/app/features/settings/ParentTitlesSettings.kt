package org.viptv.app.features.settings

import org.viptv.app.components.AppTextField
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.Button
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.TextButton
import org.viptv.app.features.settings.TvConfirmDialog

private data class TitleChoice(val kind: String, val id: String, val title: String, val action: String,
    val row: String? = null, val saved: ApprovedTitle? = null, val blocked: BlockedTitle? = null,
    val candidate: org.viptv.engine.wire.Card? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ParentTitlesSettings(state: ParentTitlesState, busy: Boolean, error: String?, back: () -> Unit,
    search: (String) -> Unit, refresh: (Boolean) -> Unit, approve: (String, org.viptv.engine.wire.Card) -> Unit,
    revoke: (ApprovedTitle) -> Unit, block: ((org.viptv.engine.wire.Card) -> Unit)? = null,
    unblock: ((BlockedTitle) -> Unit)? = null, refreshBlocked: ((Boolean) -> Unit)? = null,
    first: FocusRequester? = null, backLabel: String = "Back to parental controls", television: Boolean = false, scale: Float = 1f) {
    val blocks = block != null && unblock != null && refreshBlocked != null
    var query by remember(state.profile) { mutableStateOf(state.query) }
    var choice by remember(state.profile) { mutableStateOf<TitleChoice?>(null) }
    if (first != null) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val compact = maxWidth < 640.dp
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!compact) TextButton(back, modifier = if (first != null) Modifier.focusRequester(first) else Modifier) { Text(backLabel) }
                Text(if (blocks) "Approved and blocked titles" else "Approved titles", style = MaterialTheme.typography.headlineMedium)
                Text("For ${state.profileName}", style = MaterialTheme.typography.titleMedium)
                Text(if (blocks) "Allow individual titles beyond this profile’s age limit, or block titles entirely. Adult titles cannot be approved. Search uses the integrations enabled for this profile."
                    else "Allow individual titles beyond this profile’s age limit. Adult titles cannot be approved. Search uses the integrations enabled for this profile.", color = Palette.secondary)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Palette.danger) }
                state.notice?.let { Text(it, color = Palette.secondary) }
                AppTextField(query, { query = it.take(200) }, label = "Search titles", enabled = !busy, modifier = Modifier.fillMaxWidth())
                Button({ search(query) }, enabled = !busy && query.isNotBlank()) { Text("Search titles") }
            }
        }
        if (state.searched && state.rows.isEmpty()) item { Text("No searchable integrations are available for this profile.", color = Palette.secondary) }
        state.rows.forEach { row ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.title, style = MaterialTheme.typography.titleLarge)
                    row.message?.let { Text(ServerMessages.human(it, ServerMessages.PARENT_ROW), color = Palette.secondary) }
                    if (row.items.isEmpty()) Text(if (row.state == "Ready") "No matching titles." else "These results are unavailable. Try searching again.", color = Palette.secondary)
                }
            }
            items(row.items) { item ->
                val card = item.card
                val cardKey = cardLookupKey(card)
                val approved = state.isApproved(item)
                val savedBlocked = state.isSavedBlocked(item)
                val blocked = savedBlocked || item.blocked
                val blockLabel = when {
                    item.blocked && !savedBlocked && card.identity.isAnimeSeason() -> "Blocked with its show"
                    blocked -> "Blocked"
                    else -> "Block title"
                }
                val approveFocus = remember(cardKey) { FocusRequester() }
                var blockHadFocus by remember(cardKey) { mutableStateOf(false) }
                var restoreApprove by remember(cardKey) { mutableStateOf(false) }
                LaunchedEffect(blocked, restoreApprove) {
                    if (blocked && restoreApprove) {
                        restoreApprove = false
                        withFrameNanos { }
                        runCatching { approveFocus.requestFocus() }
                    }
                }
                ParentTitleRowCard(card.title, card.identity.kind, item.message?.let { ServerMessages.human(it, ServerMessages.PARENT_TITLE) }) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({ choice = TitleChoice(card.identity.kind, card.identity.id, card.title, "approve",
                            row.id, candidate = card) },
                            modifier = Modifier.focusRequester(approveFocus).onFocusChanged { if (it.isFocused) blockHadFocus = false },
                            enabled = !busy && item.approval_supported && !approved) { Text(if (approved) "Approved" else "Approve title") }
                        if (blocks && (card.identity.kind == "movie" || card.identity.kind == "series")) {
                            if (blocked) Text(blockLabel, color = Palette.secondary)
                            else {
                                DisposableEffect(cardKey) { onDispose { if (blockHadFocus) restoreApprove = true } }
                                TextButton({ choice = TitleChoice(card.identity.kind, card.identity.id, card.title, "block",
                                    row.id, candidate = card) },
                                    modifier = Modifier.onFocusChanged { if (it.isFocused) blockHadFocus = true },
                                    enabled = !busy) { Text(blockLabel) }
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HorizontalDivider(color = Palette.raised)
                Text("Approved titles", style = MaterialTheme.typography.titleLarge)
                OutlinedButton({ refresh(false) }, enabled = !busy) { Text("Refresh approved titles") }
                if (state.loaded && state.approved.isEmpty()) Text("No titles have been approved for ${state.profileName}.", color = Palette.secondary)
            }
        }
        items(state.approved) { title ->
            ParentTitleRowCard(title.name ?: title.id, title.type, null) {
                TextButton({ choice = TitleChoice(title.type, title.id, title.name ?: title.id, "revoke", saved = title) },
                    enabled = !busy) { Text("Remove approval", color = Palette.danger) }
            }
        }
        if (state.nextOffset != null) item { OutlinedButton({ refresh(true) }, enabled = !busy) { Text("Load more approvals") } }
        if (blocks) {
            val refreshBlockedList = requireNotNull(refreshBlocked)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(color = Palette.raised)
                    Text("Blocked titles", style = MaterialTheme.typography.titleLarge)
                    Text("Blocked titles stay hidden for ${state.profileName}, even when they are approved.", color = Palette.secondary)
                    OutlinedButton({ refreshBlockedList(false) }, enabled = !busy) { Text("Refresh blocked titles") }
                    if (state.blockedLoaded && state.blocked.isEmpty()) Text("No titles are blocked for ${state.profileName}.", color = Palette.secondary)
                }
            }
            items(state.blocked) { title ->
                ParentTitleRowCard(title.name ?: title.id, title.type, null) {
                    TextButton({ choice = TitleChoice(title.type, title.id, title.name ?: title.id, "unblock", blocked = title) },
                        enabled = !busy) { Text("Unblock title") }
                }
            }
            if (state.blockedNextOffset != null) item { OutlinedButton({ refreshBlockedList(true) }, enabled = !busy) { Text("Load more blocked titles") } }
        }
    }
    }
    choice?.let { selected ->
        val title = when (selected.action) {
            "approve" -> "Approve this title?"
            "block" -> "Block this title?"
            "unblock" -> "Unblock this title?"
            else -> "Remove this approval?"
        }
        val body = when (selected.action) {
            "approve" -> "Allow ${selected.title} for ${state.profileName}? The server checks the title before saving."
            "block" -> "Hide ${selected.title} from ${state.profileName}? A block outranks an approval."
            "unblock" -> "Show ${selected.title} to ${state.profileName} again? This profile’s age restrictions still apply."
            else -> "Remove ${selected.title} from ${state.profileName}’s approved titles? The profile’s age restrictions will apply again."
        }
        val action = when (selected.action) {
            "approve" -> "Approve"
            "block" -> "Block"
            "unblock" -> "Unblock"
            else -> "Remove approval"
        }
        val run = {
            if (!busy) {
                when (selected.action) {
                    "approve" -> approve(requireNotNull(selected.row), requireNotNull(selected.candidate))
                    "block" -> requireNotNull(block).invoke(requireNotNull(selected.candidate))
                    "unblock" -> requireNotNull(unblock).invoke(requireNotNull(selected.blocked))
                    else -> revoke(requireNotNull(selected.saved))
                }
                choice = null
            }
        }
        if (television) TvConfirmDialog(scale, title, body, confirm = action, danger = selected.action != "approve",
            busy = busy, onConfirm = run, onDismiss = { choice = null })
        else InputAlertDialog(onDismissRequest = { if (!busy) choice = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = { TextButton(run, enabled = !busy) { Text(action) } },
            dismissButton = { TextButton({ choice = null }, enabled = !busy) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParentTitleRowCard(title: String, kind: String, message: String?, action: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(when (kind) { "series" -> "Series"; "movie" -> "Movie"; else -> kind }, color = Palette.secondary)
            message?.let { Text(it, color = Palette.secondary) }
            action()
        }
    }
}
