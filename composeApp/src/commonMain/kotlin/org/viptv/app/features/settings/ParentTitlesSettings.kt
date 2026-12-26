package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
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
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.features.settings.TvConfirmDialog

internal const val PARENT_TITLES_QUERY_LIMIT = 200
internal const val SearchFocusKey = "\u0000search"
internal const val OtherFocusKey = "\u0000other"

internal data class TitleChoice(val kind: String, val id: String, val title: String, val action: String,
    val row: String? = null, val saved: ApprovedTitle? = null, val blocked: BlockedTitle? = null,
    val candidate: org.viptv.engine.wire.Card? = null, val focusKey: String? = null)

internal data class ParentTitlesRestore(val key: String, val serial: Int)

internal class ParentTitlesRowTargets {
    var approve: FocusRequester? = null
    var block: FocusRequester? = null
    var approveEnabled = false
    var blockEnabled = false
}

internal class ParentTitlesFocusState {
    val targets = mutableMapOf<String, ParentTitlesRowTargets>()
    val search = FocusRequester()
    var focusedKey: String? = null
    var pendingBlockKey: String? = null
    var restore by mutableStateOf<ParentTitlesRestore?>(null)
    private var serial = 0

    fun changed(key: String, focused: Boolean) {
        if (focused) focusedKey = key else if (focusedKey == key) focusedKey = null
    }

    fun requestRestore(key: String) {
        restore = ParentTitlesRestore(key, ++serial)
    }

    fun clearRestore(request: ParentTitlesRestore) {
        if (restore == request) restore = null
    }
}

private fun rowFocusKey(row: ParentTitleRow, card: org.viptv.engine.wire.Card) =
    "${row.id}\u0000${cardLookupKey(card)}"

private suspend fun focusNearestControl(key: String, focus: ParentTitlesFocusState, rowKeys: List<String>) {
    val index = rowKeys.indexOf(key)
    val after = if (index >= 0) rowKeys.drop(index + 1) else emptyList()
    val before = if (index > 0) rowKeys.take(index).reversed() else emptyList()
    repeat(5) { attempt ->
        if (attempt > 0) withFrameNanos { }
        val candidates = buildList {
            if (index >= 0) focus.targets[key]?.let { target -> if (target.approveEnabled) target.approve?.let(::add) }
            for (rowKey in after) focus.targets[rowKey]?.let { target ->
                if (target.approveEnabled) target.approve?.let(::add)
                if (target.blockEnabled) target.block?.let(::add)
            }
            for (rowKey in before) focus.targets[rowKey]?.let { target ->
                if (target.blockEnabled) target.block?.let(::add)
                if (target.approveEnabled) target.approve?.let(::add)
            }
            add(focus.search)
        }
        if (candidates.any { it.requestPlacedFocus() }) return
    }
}

internal class ParentTitleResult(val key: String, val card: org.viptv.engine.wire.Card, val approved: Boolean, val blocked: Boolean,
    val blockLabel: String, val approveFocus: FocusRequester, val blockFocus: FocusRequester,
    val approveEnabled: Boolean, val blockEnabled: Boolean, private val row: ParentTitleRow) {
    val blockable get() = card.identity.kind == "movie" || card.identity.kind == "series"

    fun approval() = TitleChoice(card.identity.kind, card.identity.id, card.title, "approve", row.id, candidate = card)

    fun block() = TitleChoice(card.identity.kind, card.identity.id, card.title, "block", row.id, candidate = card, focusKey = key)
}

@Composable
internal fun rememberParentTitleResult(state: ParentTitlesState, row: ParentTitleRow, item: ParentTitleItem, busy: Boolean,
    pageFocus: ParentTitlesFocusState): ParentTitleResult {
    val card = item.card
    val itemKey = rowFocusKey(row, card)
    val approved = state.isApproved(item)
    val savedBlocked = state.isSavedBlocked(item)
    val blocked = savedBlocked || item.blocked
    val blockLabel = when {
        item.blocked && !savedBlocked && card.identity.isAnimeSeason() -> "Blocked with its show"
        blocked -> "Blocked"
        else -> "Block title"
    }
    val approveFocus = remember(itemKey) { FocusRequester() }
    val blockFocus = remember(itemKey) { FocusRequester() }
    val target = remember(itemKey) { ParentTitlesRowTargets() }
    val approveEnabled = !busy && item.approval_supported && !approved
    val blockEnabled = !busy && !blocked
    SideEffect {
        target.approve = approveFocus
        target.block = blockFocus
        target.approveEnabled = approveEnabled
        target.blockEnabled = blockEnabled
        pageFocus.targets[itemKey] = target
    }
    DisposableEffect(itemKey) {
        onDispose { if (pageFocus.targets[itemKey] === target) pageFocus.targets.remove(itemKey) }
    }
    var wasBlocked by remember(itemKey) { mutableStateOf(blocked) }
    val focusedAtBlock = pageFocus.focusedKey == itemKey
    LaunchedEffect(blocked) {
        if (blocked && !wasBlocked) {
            val focused = pageFocus.focusedKey
            val focusedNow = focusedAtBlock || focused == itemKey
            val movedOn = focused != null && focused != itemKey
            val pending = pageFocus.pendingBlockKey == itemKey
            if (pending) pageFocus.pendingBlockKey = null
            if (!(pending && movedOn) && (pending || focusedNow)) pageFocus.requestRestore(itemKey)
        }
        wasBlocked = blocked
    }
    return ParentTitleResult(itemKey, card, approved, blocked, blockLabel, approveFocus, blockFocus, approveEnabled, blockEnabled, row)
}

internal fun parentTitlesHeading(blocks: Boolean) = if (blocks) "Approved and blocked titles" else "Approved titles"

internal fun parentTitlesIntro(blocks: Boolean) =
    if (blocks) "Allow individual titles beyond this profile’s age limit, or block titles entirely. Adult titles cannot be approved. Search uses the integrations enabled for this profile."
    else "Allow individual titles beyond this profile’s age limit. Adult titles cannot be approved. Search uses the integrations enabled for this profile."

internal fun parentTitlesNoResults(row: ParentTitleRow) =
    if (row.state == "Ready") "No matching titles." else "These results are unavailable. Try searching again."

internal fun parentTitleKind(kind: String) = when (kind) { "series" -> "Series"; "movie" -> "Movie"; else -> kind }

internal fun ApprovedTitle.removal() = TitleChoice(type, id, name ?: id, "revoke", saved = this)

internal fun BlockedTitle.unblocking() = TitleChoice(type, id, name ?: id, "unblock", blocked = this)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ParentTitlesSettings(state: ParentTitlesState, busy: Boolean, error: String?, back: () -> Unit,
    search: (String) -> Unit, refresh: (Boolean) -> Unit, approve: (String, org.viptv.engine.wire.Card) -> Unit,
    revoke: (ApprovedTitle) -> Unit, block: ((org.viptv.engine.wire.Card) -> Unit)? = null,
    unblock: ((BlockedTitle) -> Unit)? = null, refreshBlocked: ((Boolean) -> Unit)? = null,
    first: FocusRequester? = null, backLabel: String = "Back to parental controls", television: Boolean = false, scale: Float = 1f,
    sidebar: FocusRequester? = null, retry: () -> Unit = { refresh(false) }) {
    val blocks = block != null && unblock != null && refreshBlocked != null
    var query by remember(state.profile) { mutableStateOf(state.query) }
    var choice by remember(state.profile) { mutableStateOf<TitleChoice?>(null) }
    var saving by remember(state.profile) { mutableStateOf(false) }
    val pageFocus = remember(state.profile) { ParentTitlesFocusState() }
    val rowKeys = state.rows.flatMap { row -> row.items.map { rowFocusKey(row, it.card) } }
    val restore = pageFocus.restore
    LaunchedEffect(choice) {
        val selected = choice
        if (selected?.action == "block") pageFocus.pendingBlockKey = selected.focusKey
    }
    LaunchedEffect(busy) {
        val pending = pageFocus.pendingBlockKey ?: return@LaunchedEffect
        if (!busy && choice == null && pageFocus.targets[pending]?.blockEnabled == true) pageFocus.pendingBlockKey = null
    }
    LaunchedEffect(restore, busy, rowKeys) {
        if (restore == null || busy) return@LaunchedEffect
        val focused = pageFocus.focusedKey
        if (focused != null && focused != restore.key) {
            pageFocus.clearRestore(restore)
            return@LaunchedEffect
        }
        pageFocus.clearRestore(restore)
        focusNearestControl(restore.key, pageFocus, rowKeys)
    }
    if (first != null) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    if (television) TvParentTitles(state, busy, saving, error, query, { query = it }, pageFocus, blocks, back, backLabel,
        search = { saving = false; search(it) }, refresh = { saving = false; refresh(it) },
        refreshBlocked = { saving = false; refreshBlocked?.invoke(it) }, retry = { saving = false; retry() },
        choose = { choice = it }, first, sidebar, scale)
    else BoxWithConstraints(Modifier.fillMaxSize()) {
    val compact = maxWidth < 640.dp
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!compact) TextButton(back, modifier = (if (first != null) Modifier.focusRequester(first) else Modifier)
                    .onFocusChanged { pageFocus.changed(OtherFocusKey, it.isFocused) }) { Text(backLabel) }
                Text(parentTitlesHeading(blocks), style = MaterialTheme.typography.headlineMedium)
                Text("For ${state.profileName}", style = MaterialTheme.typography.titleMedium)
                Text(parentTitlesIntro(blocks), color = Palette.secondary)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Palette.danger) }
                state.notice?.let { Text(it, color = Palette.secondary) }
                AppTextField(query, { query = it.take(PARENT_TITLES_QUERY_LIMIT) }, label = "Search titles", enabled = !busy,
                    modifier = Modifier.fillMaxWidth().focusRequester(pageFocus.search).onFocusChanged { pageFocus.changed(SearchFocusKey, it.isFocused) })
                Button({ search(query) }, modifier = Modifier.onFocusChanged { pageFocus.changed(OtherFocusKey, it.isFocused) },
                    enabled = !busy && query.isNotBlank()) { Text("Search titles") }
            }
        }
        if (state.searched && state.rows.isEmpty()) item { Text("No searchable integrations are available for this profile.", color = Palette.secondary) }
        state.rows.forEach { row ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.title, style = MaterialTheme.typography.titleLarge)
                    row.message?.let { Text(ServerMessages.human(it, ServerMessages.PARENT_ROW), color = Palette.secondary) }
                    if (row.items.isEmpty()) Text(parentTitlesNoResults(row), color = Palette.secondary)
                }
            }
            items(row.items) { item ->
                val card = item.card
                val result = rememberParentTitleResult(state, row, item, busy, pageFocus)
                ParentTitleRowCard(card.title, card.identity.kind, item.message?.let { ServerMessages.human(it, ServerMessages.PARENT_TITLE) }) {
                    FlowRow(Modifier.onFocusChanged { pageFocus.changed(result.key, it.hasFocus) },
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({ choice = result.approval() },
                            modifier = Modifier.focusRequester(result.approveFocus),
                            enabled = result.approveEnabled) { Text(if (result.approved) "Approved" else "Approve title") }
                        if (blocks && result.blockable) {
                            if (result.blocked) Text(result.blockLabel, color = Palette.secondary)
                            else TextButton({ choice = result.block() },
                                modifier = Modifier.focusRequester(result.blockFocus),
                                enabled = result.blockEnabled) { Text(result.blockLabel) }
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
                TextButton({ choice = title.removal() },
                    modifier = Modifier.onFocusChanged { pageFocus.changed(OtherFocusKey, it.isFocused) },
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
                    TextButton({ choice = title.unblocking() },
                        modifier = Modifier.onFocusChanged { pageFocus.changed(OtherFocusKey, it.isFocused) },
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
                saving = true
                when (selected.action) {
                    "approve" -> { pageFocus.pendingBlockKey = null; approve(requireNotNull(selected.row), requireNotNull(selected.candidate)) }
                    "block" -> { pageFocus.pendingBlockKey = selected.focusKey; requireNotNull(block).invoke(requireNotNull(selected.candidate)) }
                    "unblock" -> { pageFocus.pendingBlockKey = null; requireNotNull(unblock).invoke(requireNotNull(selected.blocked)) }
                    else -> { pageFocus.pendingBlockKey = null; revoke(requireNotNull(selected.saved)) }
                }
                choice = null
            }
        }
        val dismiss = { if (!busy) { choice = null; pageFocus.pendingBlockKey = null } }
        if (television) TvConfirmDialog(scale, title, body, confirm = action, danger = selected.action != "approve",
            busy = busy, onConfirm = run, onDismiss = dismiss)
        else InputAlertDialog(onDismissRequest = dismiss,
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                if (selected.action == "revoke") DangerConfirmButton(action, onClick = run, enabled = !busy)
                else TextButton(run, enabled = !busy) { Text(action) }
            },
            dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParentTitleRowCard(title: String, kind: String, message: String?, action: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(parentTitleKind(kind), color = Palette.secondary)
            message?.let { Text(it, color = Palette.secondary) }
            action()
        }
    }
}
