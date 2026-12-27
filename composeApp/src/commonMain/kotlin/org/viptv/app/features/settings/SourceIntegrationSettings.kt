package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.JsonObject
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.pageRow
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.Button
import org.viptv.app.components.TextButton
import org.viptv.app.components.Checkbox
import org.viptv.app.components.FilterChip
import org.viptv.app.components.TitleActionRow
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.LocalUnreadAccess
import org.viptv.app.components.UnreadPartLine
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.rememberFormSave
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.state.sourceIntegrationConfigureTarget
import org.viptv.app.state.sourceIntegrationTarget
import org.viptv.app.state.xtreamActionTarget
import org.viptv.app.state.xtreamFormTarget
import com.composables.icons.lucide.*

@Composable
internal fun SourceIntegrationSettings(snapshot: SourceIntegrationSnapshot, loaded: Boolean, busy: Boolean, error: String?,
    serverMode: Boolean, xtreamConnections: List<XtreamConnection>?, xtreamConnectionsError: String?,
    retry: () -> Unit, configure: (String, JsonObject, () -> Unit) -> Unit, remove: (String) -> Unit, television: Boolean = false,
    profileName: String? = null, origin: String? = null, tvScale: Float = 1f, first: androidx.compose.ui.focus.FocusRequester? = null,
    left: androidx.compose.ui.focus.FocusRequester? = null, canManage: Boolean = true,
    onOpenLiveOrganize: (() -> Unit)? = null,
    xtreamDefaultLive: Long? = null, xtreamNotice: String? = null,
    xtreamCanManage: Boolean = true, xtreamManageNote: String? = null,
    createXtream: (String, String, String, String, XtreamScopes, () -> Unit) -> Unit = { _, _, _, _, _, _ -> },
    updateXtream: (Long, String, XtreamScopes, () -> Unit) -> Unit = { _, _, _, _ -> },
    replaceXtreamPassword: (Long, String, () -> Unit) -> Unit = { _, _, _ -> },
    syncXtream: (Long) -> Unit = {}, checkXtream: (Long) -> Unit = {},
    setXtreamDefault: (Long) -> Unit = {}, removeXtream: (Long) -> Unit = {}) {
    var editing by remember { mutableStateOf<SourceIntegrationSchema?>(null) }
    var deleting by remember { mutableStateOf<SourceIntegrationSchema?>(null) }
    var xtreamMode by remember { mutableStateOf<XtreamFormMode?>(null) }
    var xtreamEditing by remember { mutableStateOf<XtreamConnection?>(null) }
    var xtreamDeleting by remember { mutableStateOf<XtreamConnection?>(null) }
    var asked by remember { mutableStateOf(!serverMode) }
    LaunchedEffect(serverMode) { if (serverMode) retry(); asked = true }
    val reading = busy || !asked
    if (television) {
        val schema = editing
        if (schema != null) {
            val form = rememberFormSave(sourceIntegrationConfigureTarget(schema.plugin_id))
            org.viptv.app.components.InputPopup(onDismissRequest = { if (!form.pending) editing = null }) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvSourceIntegrationPage(schema, form.pending, form.failure, { if (!form.pending) editing = null }, { configuration ->
                        form.sent()
                        configure(schema.plugin_id, configuration) {
                            if (editing?.plugin_id == schema.plugin_id) editing = null
                        }
                    }, tvScale, profileName, origin)
                }
            }
        }
        org.viptv.app.components.TvFocusScroll(horizontal = false) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                TvSourceIntegrationList(snapshot, loaded, reading, error, retry, { editing = it }, { deleting = it }, tvScale,
                    first = first, left = left, profileName = profileName, canManage = canManage)
            }
        }
        deleting?.let { target -> TvSourceRemoveConfirmation(target, profileName, busy, tvScale,
            confirm = { target.connection_id?.let(remove); deleting = null },
            dismiss = { if (!busy) deleting = null }) }
        return
    }
    BoxWithConstraints {
        val compact = maxWidth < 640.dp
        val sources = snapshot.schemas.filterNot { serverMode && it.plugin_id.isXtreamPlugin() }
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (compact) TextButton(retry, enabled = !busy) { Text("Refresh") }
            else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SettingsPaneTitle("Source integrations")
                TextButton(retry, enabled = !busy) { Text("Refresh") }
            }
            Text("Accounts, playlists and providers for this profile. Saved credentials are never displayed.",
                fontSize = 13.sp, lineHeight = 19.sp, color = Palette.secondary)
            xtreamNotice?.let { Text(it, fontSize = 13.sp, color = Palette.secondary) }
            if (serverMode) {
                XtreamAccountsSection(
                    connections = xtreamConnections, error = xtreamConnectionsError, reading = reading, retry = retry,
                    defaultLive = xtreamDefaultLive, busy = busy,
                    canManage = xtreamCanManage, manageNote = xtreamManageNote,
                    add = { xtreamMode = XtreamFormMode.Create; xtreamEditing = null },
                    edit = { xtreamMode = XtreamFormMode.Edit; xtreamEditing = it },
                    password = { xtreamMode = XtreamFormMode.Password; xtreamEditing = it },
                    check = checkXtream, sync = syncXtream, setDefault = setXtreamDefault,
                    remove = { xtreamDeleting = it }, onOpenLiveOrganize = onOpenLiveOrganize)
            }
            SourcesSection(sources, sourceListState(sources.size.takeIf { loaded || it > 0 }, reading, error), error, busy, retry, canManage, profileName,
                configure = { editing = it }, remove = { deleting = it })
        }
    }
    editing?.let { schema ->
        val form = rememberFormSave(sourceIntegrationConfigureTarget(schema.plugin_id))
        val dismiss = { if (!form.pending) editing = null }
        val save: (JsonObject) -> Unit = { configuration ->
            form.sent()
            configure(schema.plugin_id, configuration) {
                if (editing?.plugin_id == schema.plugin_id) editing = null
            }
        }
        SourceIntegrationForm(schema, form.pending, form.failure, dismiss, save = save)
    }
    deleting?.let { schema -> InputAlertDialog(onDismissRequest = { deleting = null }, title = { Text("Remove ${schema.name}?") },
        text = { Text("This removes its saved credentials and source assignment from this profile.") },
        confirmButton = { DangerConfirmButton("Remove", onClick = { schema.connection_id?.let(remove); deleting = null }, enabled = !busy) },
        dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } }) }
    xtreamMode?.let { mode ->
        val target = xtreamEditing
        val close = { xtreamMode = null; xtreamEditing = null }
        XtreamFormDialog(mode, target, busy, close, onSave = { name, url, username, password, scopes ->
            when {
                target == null -> createXtream(name, url, username, password, scopes, close)
                mode == XtreamFormMode.Password -> replaceXtreamPassword(target.id, password, close)
                else -> updateXtream(target.id, name, scopes, close)
            }
        })
    }
    xtreamDeleting?.let { connection ->
        InputAlertDialog(onDismissRequest = { if (!busy) xtreamDeleting = null }, title = { Text("Remove ${connection.name}?") },
            text = { Text("This removes the connection and its saved credentials. Its catalogues and live channels stop showing. Viewing history is kept.") },
            confirmButton = { DangerConfirmButton("Remove", onClick = { removeXtream(connection.id); xtreamDeleting = null }, enabled = !busy) },
            dismissButton = { TextButton({ xtreamDeleting = null }, enabled = !busy) { Text("Cancel") } })
    }
}

internal fun String.isXtreamPlugin(): Boolean = contains("xtream", ignoreCase = true)

private enum class XtreamCardAction { Check, Sync }

@Composable
private fun XtreamAccountsSection(connections: List<XtreamConnection>?, error: String?, reading: Boolean, retry: () -> Unit,
    defaultLive: Long?, busy: Boolean,
    canManage: Boolean, manageNote: String?, add: () -> Unit, edit: (XtreamConnection) -> Unit,
    password: (XtreamConnection) -> Unit, check: (Long) -> Unit, sync: (Long) -> Unit,
    setDefault: (Long) -> Unit, remove: (XtreamConnection) -> Unit, onOpenLiveOrganize: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SourceSectionHeader("IPTV & Xtream accounts", "Live TV, movies and series from your provider logins.")
        if (canManage) Button(add, Modifier.fillMaxWidth().heightIn(min = 44.dp), enabled = !busy,
            shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
            Icon(Lucide.Plus, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text("Add Xtream account", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        val unread = LocalUnreadAccess.current.sources
        if (unread != null) UnreadPartLine(unread)
        else if (error == null) settingsGateMessage(canManage, manageNote, null)?.let { Text(it.text, fontSize = 13.sp, color = Palette.secondary) }
        if (canManage && onOpenLiveOrganize != null) TextButton({ onOpenLiveOrganize() }, enabled = !busy) {
            Icon(Lucide.List, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Organize live channels")
        }
        SourceListStatus(sourceListState(connections?.size, reading, error), xtreamListCopy, error, busy, retry)
        val shown = connections.orEmpty()
        val live = shown.filter { it.scopes.enabled && it.scopes.live }
        if (live.size > 1) {
            Text("Default live playlist", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                live.forEach { connection ->
                    FilterChip(selected = defaultLive == connection.id,
                        onClick = { if (canManage && !busy) setDefault(connection.id) },
                        enabled = canManage && !busy, label = { Text(connection.name, fontSize = 12.sp) })
                }
            }
        }
        shown.forEach { connection ->
            XtreamConnectionCard(connection, defaultLive == connection.id, busy, canManage,
                edit = { edit(connection) }, password = { password(connection) },
                check = { check(connection.id) }, sync = { sync(connection.id) },
                useDefault = { setDefault(connection.id) }, remove = { remove(connection) })
        }
    }
}

@Composable
private fun XtreamConnectionCard(connection: XtreamConnection, defaultLive: Boolean, busy: Boolean, canManage: Boolean,
    edit: () -> Unit, password: () -> Unit, check: () -> Unit, sync: () -> Unit, useDefault: () -> Unit, remove: () -> Unit) {
    val status = xtreamStatusLabel(connection)
    val editable = canManage && !busy && connection.credentialsEncrypted
    val mutations = LocalPendingMutation.current
    val target = xtreamActionTarget(connection.id)
    val pending = mutations.isPending(target)
    var pressed by remember(connection.id) { mutableStateOf<XtreamCardAction?>(null) }
    LaunchedEffect(pending, mutations.failure(target)) { if (!pending && mutations.failure(target) == null) pressed = null }
    val now = xtreamNowMillis()
    Surface(Modifier.pageRow(), shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Lucide.Server, null, Modifier.size(20.dp), tint = Palette.secondary)
                TitleActionRow(
                    title = { Text(connection.name, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.weight(1f),
                    spacing = 8.dp,
                    stackedSpacing = 4.dp,
                    stackedAlignment = Alignment.Start,
                    actionRowSpacing = 4.dp,
                    actionVerticalAlignment = Alignment.CenterVertically,
                    actions = {
                        SourcePill(status, when (status) {
                            "Active" -> Palette.accent
                            "Expired" -> Palette.danger
                            else -> Palette.tertiary
                        })
                        if (defaultLive) SourcePill("Default live", Palette.accent)
                        if (connection.filterAdult) SourcePill("XXX filtered", Palette.secondary)
                    },
                )
            }
            Text(xtreamSyncLabel(connection.refresh), fontSize = 13.sp, color = Palette.secondary)
            xtreamStreamsLabel(connection)?.let { Text(it, fontSize = 13.sp, color = Palette.body) }
            connection.accountInfo?.expDate?.let { exp ->
                val label = xtreamDateLabel(exp) ?: exp
                val warn = xtreamExpiresSoon(exp, now)
                Text(if (status == "Expired") "Expired $label" else "Expires $label",
                    fontSize = 13.sp, color = if (warn) Palette.danger else Palette.secondary)
            }
            xtreamServerLabel(connection)?.let { Text(it, fontSize = 13.sp, color = Palette.secondary) }
            xtreamCountsLabel(connection.refresh.counts)?.let { Text(it, fontSize = 13.sp, color = Palette.secondary) }
            xtreamScopeSummary(connection.scopes).let { Text("Content: $it", fontSize = 12.sp, color = Palette.tertiary) }
            connection.refresh.error?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = Palette.danger) }
            if (!connection.credentialsEncrypted) Text("Operator migration required before this connection can be changed.",
                fontSize = 12.sp, lineHeight = 18.sp, color = Palette.secondary)
            XtreamActions {
                TextButton(edit, enabled = editable) { Text("Edit") }
                TextButton({ pressed = XtreamCardAction.Check; check() }, enabled = canManage && !busy && !pending) {
                    if (pending && pressed == XtreamCardAction.Check) RunningAction("Checking…") else Text("Check info")
                }
                TextButton({ pressed = XtreamCardAction.Sync; sync() }, enabled = editable && !connection.refresh.running && !pending) {
                    if (pending && pressed == XtreamCardAction.Sync) RunningAction("Syncing…") else Text("Sync")
                }
                TextButton(password, enabled = editable) { Text("Password") }
                if (connection.scopes.enabled && connection.scopes.live && !defaultLive)
                    TextButton(useDefault, enabled = canManage && !busy && !pending) { Text("Set default") }
                DangerConfirmButton("Remove", remove, enabled = editable && !pending)
            }
            MutationFailure(target)
        }
    }
}

@Composable
private fun RunningAction(label: String) {
    MutationSpinner(16.dp, color = Palette.secondary)
    Spacer(Modifier.width(6.dp))
    Text(label)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun XtreamActions(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}

@Composable
private fun SourcesSection(schemas: List<SourceIntegrationSchema>, state: SourceListState, error: String?, busy: Boolean, retry: () -> Unit,
    canManage: Boolean, profileName: String?, configure: (SourceIntegrationSchema) -> Unit,
    remove: (SourceIntegrationSchema) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SourceSectionHeader("M3U playlists & VIPTV Sources", "Playlists and metadata providers for this profile.")
        SourceListStatus(state, playlistListCopy, error, busy, retry)
        schemas.forEach { schema ->
            SourceCard(schema, canManage, configure = { configure(schema) }, remove = if (schema.connection_id != null) ({ remove(schema) }) else null)
        }
        Text("Applies to ${profileName?.let { "$it’s" } ?: "this"} profile only. Saved values are never shown again. To change one, enter a new value.",
            fontSize = 12.sp, lineHeight = 18.sp, color = Palette.tertiary)
    }
}

@Composable
private fun SourceCard(schema: SourceIntegrationSchema, canManage: Boolean, configure: () -> Unit, remove: (() -> Unit)?) {
    val available = schema.runtime_enabled
    val ready = available && schema.state == "Ready"
    val configured = schema.connection_id != null
    val removal = sourceIntegrationTarget(schema.connection_id.orEmpty())
    Surface(Modifier.pageRow(), shape = RoundedCornerShape(16.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(sourceIntegrationIcon(schema.plugin_id), null, Modifier.size(20.dp), tint = Palette.secondary)
                TitleActionRow(
                    title = {
                        Column {
                            Text(schema.name, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                            Text(sourceIntegrationRole(schema.plugin_id), fontSize = 12.sp, color = Palette.secondary)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    spacing = 10.dp,
                    stackedSpacing = 4.dp,
                    stackedAlignment = Alignment.Start,
                    actionRowSpacing = 4.dp,
                    actionVerticalAlignment = Alignment.CenterVertically,
                    actions = {
                        SourcePill(when {
                            ready -> "Ready"
                            available -> "Needs configuration"
                            else -> "Unavailable"
                        }, when {
                            ready -> Palette.accent
                            available -> Palette.tertiary
                            else -> Palette.danger
                        })
                        if (configured) SourcePill("Saved", Palette.secondary)
                    },
                )
            }
            Text(sourceIntegrationDetail(schema), fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
            if (available && canManage) Column(Modifier.revealedOnFailure(removal), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    val removing = LocalPendingMutation.current.isPending(removal)
                    Button(configure, Modifier.heightIn(min = 40.dp), enabled = !removing, shape = RoundedCornerShape(10.dp)) {
                        Text(if (configured) "Replace" else "Configure", fontSize = 14.sp)
                    }
                    remove?.let { DangerConfirmButton("Remove", it, pending = removing, pendingLabel = "Removing…") }
                }
                MutationFailure(removal)
            }
        }
    }
}

@Composable
private fun SourceSectionHeader(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, fontSize = 12.sp, lineHeight = 17.sp, color = Palette.secondary)
    }
    HorizontalDivider(color = Palette.raised, thickness = 1.dp)
}

@Composable
internal fun SourcePill(text: String, color: androidx.compose.ui.graphics.Color) {
    Surface(shape = RoundedCornerShape(999.dp), color = color.copy(alpha = .16f)) {
        Text(text, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun XtreamFormDialog(mode: XtreamFormMode, connection: XtreamConnection?, busy: Boolean,
    close: () -> Unit, onSave: (String, String, String, String, XtreamScopes) -> Unit) {
    val draft = rememberXtreamDraft(mode, connection)
    val form = rememberFormSave(xtreamFormTarget(connection?.id))
    val blocked = busy || form.pending
    val onDismiss = { if (!blocked) close() }
    InputAlertDialog(onDismissRequest = onDismiss, textScrolls = true, title = { Text(xtreamFormTitle(mode)) }, text = {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            XtreamFormFields(mode, draft, blocked, form.failure, onEscape = onDismiss)
        }
    }, confirmButton = {
        TextButton({
            if (draft.valid && !blocked) {
                form.sent()
                onSave(draft.name.trim(), draft.url.trim(), draft.username.trim(), draft.password, draft.scopes)
            }
        }, enabled = draft.valid && !blocked) { FormSaveLabel(form.pending, xtreamFormAction(mode)) }
    }, dismissButton = { TextButton(onDismiss, enabled = !blocked) { Text("Cancel") } })
}

@Composable
private fun sourceIntegrationIcon(pluginId: String): androidx.compose.ui.graphics.vector.ImageVector = when {
    pluginId.isXtreamPlugin() -> Lucide.Tv
    pluginId.contains("m3u", true) || pluginId.contains("playlist", true) -> Lucide.List
    else -> Lucide.Puzzle
}

private fun sourceIntegrationRole(pluginId: String): String = when {
    pluginId.isXtreamPlugin() -> "Live channels and guide"
    pluginId.contains("m3u", true) || pluginId.contains("playlist", true) -> "Live channels from a playlist"
    else -> "Movies and series"
}

private fun sourceIntegrationDetail(schema: SourceIntegrationSchema): String {
    if (!schema.runtime_enabled) return sourceIntegrationUnavailableReason(schema.plugin_id)
    schema.savedSummary()?.let { return it }
    val names = schema.credential_fields.map { it.label }
    return when {
        names.isEmpty() -> "No configuration required"
        names.size == 1 -> names.first()
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }
}

private fun sourceIntegrationUnavailableReason(pluginId: String): String = when {
    pluginId.contains("m3u", true) || pluginId.contains("playlist", true) -> "This server doesn’t accept playlists"
    pluginId.isXtreamPlugin() -> "This server doesn’t accept Xtream accounts"
    else -> "This server doesn’t include this provider runtime"
}
