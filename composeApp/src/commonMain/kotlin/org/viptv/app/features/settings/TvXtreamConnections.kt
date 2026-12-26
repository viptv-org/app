package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.LocalTvColumnFocus
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvRetryAction
import org.viptv.app.components.TvTileLabel
import org.viptv.app.components.TvTileLabelRow
import org.viptv.app.components.readsInFull
import org.viptv.app.components.rememberFormSave
import org.viptv.app.components.TvTextField
import org.viptv.app.components.TvScrollColumn
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.tvRingReach
import org.viptv.app.components.tvRingRoom
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.state.xtreamActionTarget
import org.viptv.app.state.xtreamFormTarget
import org.viptv.app.theme.Palette

private enum class TvXtreamMode { Actions, Edit, Password, Delete }

private val TvXtreamListBottom = 72.dp

@Composable
internal fun TvXtreamConnections(connections: List<XtreamConnection>?, defaultLive: Long?, busy: Boolean, error: String?,
    notice: String?, canManage: Boolean, manageNote: String?, scale: Float, first: FocusRequester, sidebar: FocusRequester,
    request: () -> Unit, create: (String, String, String, String, XtreamScopes, () -> Unit) -> Unit,
    update: (Long, String, XtreamScopes, () -> Unit) -> Unit, replacePassword: (Long, String, () -> Unit) -> Unit, sync: (Long) -> Unit,
    setDefault: (Long) -> Unit, remove: (Long) -> Unit, check: (Long) -> Unit = {}) {
    var openId by remember { mutableStateOf<Long?>(null) }
    var creating by remember { mutableStateOf(false) }
    val mutations = LocalPendingMutation.current
    val focus = rememberTvXtreamFocus()
    val addFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { request() }
    // The Retry button holds focus until the list replaces it; the removed node would drop focus to an unrelated sidebar row.
    val loaded = connections != null
    LaunchedEffect(loaded) {
        if (!loaded) return@LaunchedEffect
        repeat(3) {
            withFrameNanos { }
            if (runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    val open = openId?.let { id -> connections?.find { it.id == id } }
    LaunchedEffect(connections, openId) { if (openId != null && connections != null && open == null) openId = null }
    val detailOpen = creating || open != null
    TvXtreamFocusEffect(focus, connections, detailOpen, mutations)
    val close: () -> Unit = {
        val target = if (creating) TvXtreamFocusKey.Add else openId?.let { TvXtreamFocusKey.Row(it) }
        creating = false
        openId = null
        if (target != null) focus.returnTo(target)
    }
    if (detailOpen) {
        TvXtreamPage(open, creating, defaultLive == open?.id, busy, error, canManage, requireNotNull(manageNote), scale, close,
            create = create, update = update, replacePassword = replacePassword,
            sync = { id -> focus.noteAction(id, TvXtreamAction.Sync); sync(id) },
            setDefault = { id -> focus.noteAction(id, TvXtreamAction.Default); setDefault(id) },
            remove = { id ->
                focus.noteAction(id, TvXtreamAction.Remove)
                focus.remove(id, connections)
                remove(id)
                creating = false
                openId = null
            },
            check = { id -> focus.noteAction(id, TvXtreamAction.Check); check(id) }, focus = focus)
        return
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvSettingsHeading(xtreamConnectionsSection, scale)
        Text("Connections belong to this account. Live, movie and series catalogues come from each one you enable.",
            color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        notice?.let { Text(it, color = Palette.secondary, fontSize = (22 * scale).sp) }
        settingsGateMessage(canManage, manageNote, error)?.let { (text, failure) ->
            Text(text, color = if (failure) Palette.danger else Palette.tertiary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        }
        val list = connections
        if (list == null) {
            if (busy || error == null) Text(if (busy) "Loading connections…" else "Connections are not loaded.", color = Palette.secondary, fontSize = (22 * scale).sp)
            TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 240.dp * scale), scale, requester = first, left = sidebar,
                enabled = !busy, keepFocus = true, activate = request) { tint ->
                Text("Retry", color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
            }
        } else {
            CompositionLocalProvider(LocalTvColumnFocus provides null) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f).tvRingRoom(tvRingReach(scale), horizontal = false),
                    contentPadding = PaddingValues(top = tvRingReach(scale), bottom = TvXtreamListBottom * scale),
                    verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                    itemsIndexed(list, key = { _, connection -> connection.id }) { index, connection ->
                        val own = remember(connection.id) { FocusRequester() }
                        val requester = if (index == 0) first else own
                        SideEffect { focus.bind(TvXtreamFocusKey.Row(connection.id), requester) }
                        val actionTarget = xtreamActionTarget(connection.id)
                        val failure = mutations.failure(actionTarget)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                            TvXtreamRow(connection, defaultLive == connection.id, scale, sidebar,
                                requester = requester,
                                onFocusedChanged = { focus.track(TvXtreamFocusKey.Row(connection.id), it) },
                                activate = { openId = connection.id })
                            if (failure != null) {
                                MutationFailure(actionTarget, Modifier.padding(horizontal = 24.dp * scale), scale = scale * 1.7f, retry = false)
                                TvRetryAction(actionTarget, scale, Modifier.fillMaxWidth().padding(horizontal = 24.dp * scale),
                                    onRetry = { focus.retryFromList(connection.id, connections, mutations) })
                            }
                        }
                    }
                    if (list.isEmpty()) item(key = "empty") {
                        Text("No Xtream connections yet.", Modifier.padding(horizontal = 24.dp * scale), color = Palette.secondary, fontSize = (22 * scale).sp)
                    }
                    if (canManage) item(key = "add") {
                        val addRequester = if (list.isEmpty()) first else addFocus
                        SideEffect { focus.bind(TvXtreamFocusKey.Add, addRequester) }
                        TvAction(Modifier.fillMaxWidth().heightIn(min = 100.dp * scale)
                            .focusProperties { left = sidebar; down = FocusRequester.Cancel; if (list.isEmpty()) up = FocusRequester.Cancel }
                            .focusRequester(addRequester), scale, ring = false,
                            enabled = !busy, keepFocus = true,
                            onFocusedChanged = { focus.track(TvXtreamFocusKey.Add, it) },
                            activate = { creating = true }, arrangement = Arrangement.Start,
                            contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                            Box(Modifier.size(60.dp * scale).background(tint.copy(alpha = 0.1f), RoundedCornerShape(14.dp * scale)),
                                contentAlignment = Alignment.Center) { Icon(Lucide.Plus, "Add an Xtream connection", Modifier.size(30.dp * scale), tint) }
                            Spacer(Modifier.width(20.dp * scale))
                            Text("Add an Xtream connection", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvXtreamRow(connection: XtreamConnection, defaultLive: Boolean, scale: Float, sidebar: FocusRequester,
    requester: FocusRequester?, onFocusedChanged: (Boolean) -> Unit = {}, activate: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    TvAction(Modifier.fillMaxWidth().heightIn(min = 100.dp * scale), scale, requester = requester, left = sidebar, ring = false,
        background = Color(0xFF191919), arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale),
        onFocusedChanged = { focused = it; onFocusedChanged(it) }, activate = activate) { tint ->
        Icon(Lucide.Server, null, Modifier.size(30.dp * scale), tint)
        Spacer(Modifier.width(20.dp * scale))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
            TvTileLabelRow(
                labels = listOfNotNull(
                    TvTileLabel(connection.name, color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.readsInFull(focused)),
                    if (defaultLive) TvTileLabel("Default live", color = tint.copy(alpha = 0.75f), fontSize = (20 * scale).sp,
                        fontWeight = FontWeight.SemiBold) else null,
                ),
                scale = scale,
                gap = 10.dp * scale,
            )
            Text(xtreamStatusLine(connection) + " · " + xtreamScopeSummary(connection.scopes), Modifier.readsInFull(focused), color = tint.copy(alpha = 0.75f),
                fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Lucide.ChevronRight, null, Modifier.size(24.dp * scale), tint)
    }
}

@Composable
internal fun TvXtreamPage(connection: XtreamConnection?, creating: Boolean, defaultLive: Boolean, busy: Boolean,
    error: String?, canManage: Boolean, manageNote: String, scale: Float, close: () -> Unit,
    create: (String, String, String, String, XtreamScopes, () -> Unit) -> Unit, update: (Long, String, XtreamScopes, () -> Unit) -> Unit,
    replacePassword: (Long, String, () -> Unit) -> Unit, sync: (Long) -> Unit, setDefault: (Long) -> Unit, remove: (Long) -> Unit,
    check: (Long) -> Unit = {}, focus: TvXtreamFocusState? = null) {
    val localFocus = remember { TvXtreamFocusState() }
    val pageFocus = focus ?: localFocus
    var mode by remember(connection?.id, creating) { mutableStateOf(if (creating) TvXtreamMode.Edit else TvXtreamMode.Actions) }
    var name by remember(connection?.id) { mutableStateOf(connection?.name.orEmpty()) }
    var url by remember(connection?.id) { mutableStateOf("") }
    var username by remember(connection?.id) { mutableStateOf("") }
    var password by remember(connection?.id) { mutableStateOf("") }
    var scopes by remember(connection?.id) { mutableStateOf(connection?.scopes ?: XtreamScopes()) }
    val initial = remember { FocusRequester() }
    val form = rememberFormSave(xtreamFormTarget(connection?.id))
    val actionPending = connection?.let { LocalPendingMutation.current.isPending(xtreamActionTarget(it.id)) } == true
    val blocked = busy || form.pending || actionPending
    val manageable = canManage && (connection == null || connection.credentialsEncrypted)
    val editable = manageable && !blocked
    val valid = when {
        creating -> name.isNotBlank() && url.isNotBlank() && username.isNotBlank() && password.isNotBlank()
        mode == TvXtreamMode.Password -> password.isNotBlank()
        mode == TvXtreamMode.Edit -> name.isNotBlank()
        else -> false
    }
    SecureWindow(secure = creating || mode == TvXtreamMode.Password)
    LaunchedEffect(mode) {
        repeat(4) {
            withFrameNanos { }
            if (runCatching { initial.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    fun change(key: String, transform: (String) -> String) {
        when (key) {
            "name" -> name = transform(name).take(200)
            "url" -> url = transform(url).take(2048)
            "username" -> username = transform(username).take(512)
            else -> password = transform(password).take(2048)
        }
    }
    fun value(key: String) = when (key) {
        "name" -> name; "url" -> url; "username" -> username; else -> password
    }
    val fields = when {
        creating -> listOf("name", "url", "username", "password")
        mode == TvXtreamMode.Password -> listOf("password")
        mode == TvXtreamMode.Edit -> listOf("name")
        else -> emptyList()
    }
    Column(Modifier.fillMaxSize()) {
                Text(xtreamConnectionsSection, color = Palette.secondary, fontSize = (24 * scale).sp)
                Spacer(Modifier.height(8.dp * scale))
                Text(if (creating) "Add an Xtream connection" else requireNotNull(connection).name,
                    Modifier.readsInFull(true), fontSize = (56 * scale).sp, lineHeight = (64 * scale).sp, letterSpacing = (-1.12f * scale).sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp * scale))
                Text(if (creating) "Enter the login your provider gave you. Saved credentials are never shown again."
                    else xtreamStatusLine(requireNotNull(connection)) + " · " + xtreamScopeSummary(requireNotNull(connection).scopes),
                    color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
                if (!creating && !requireNotNull(connection).credentialsEncrypted)
                    Text("Operator migration required before this connection can be changed.", color = Palette.tertiary,
                        fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
                if (!canManage) Text(manageNote, color = Palette.tertiary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
                (form.failure ?: error)?.let { Text("Nothing was saved. $it", color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp) }
                Spacer(Modifier.height(20.dp * scale))
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    TvScrollColumn(scale, Modifier.fillMaxSize(), Arrangement.spacedBy(14.dp * scale), end = 72.dp * scale) {
                        when (mode) {
                            TvXtreamMode.Actions -> TvXtreamActions(requireNotNull(connection), defaultLive, editable, manageable, scale, initial,
                                focus = pageFocus,
                                sync = { sync(requireNotNull(connection).id) },
                                check = { check(requireNotNull(connection).id) },
                                useDefault = { setDefault(requireNotNull(connection).id) },
                                edit = { mode = TvXtreamMode.Edit },
                                password = { mode = TvXtreamMode.Password },
                                delete = { mode = TvXtreamMode.Delete },
                                close = close)
                            TvXtreamMode.Edit, TvXtreamMode.Password -> {
                                fields.forEachIndexed { index, key ->
                                    TvXtreamField(label = when (key) {
                                        "name" -> "Connection name"; "url" -> "Server URL"; "username" -> "Username"
                                        else -> if (creating) "Password" else "New password"
                                    }, value = value(key), secret = key == "password", enabled = editable, keepFocus = manageable,
                                        scale = scale, requester = if (index == 0) initial else null) { next -> change(key) { next } }
                                }
                                if (mode == TvXtreamMode.Edit) {
                                    Text("Available content", color = Palette.secondary, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
                                    xtreamScopeRows.forEach { (key, label) ->
                                        TvXtreamScopeRow(label, scopes.flag(key), editable, scale, null,
                                            activate = { scopes = scopes.with(key, !scopes.flag(key)) })
                                    }
                                    TvXtreamScopeRow("Hide adult / XXX content", scopes.filterAdult, editable, scale, null,
                                        activate = { scopes = scopes.copy(filterAdult = !scopes.filterAdult) })
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                    TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 280.dp * scale), scale, primary = true,
                                        enabled = valid && !blocked, keepFocus = valid, activate = {
                                            val target = connection
                                            form.sent()
                                            when {
                                                target == null -> create(name.trim(), url.trim(), username.trim(), password, scopes, close)
                                                mode == TvXtreamMode.Password -> replacePassword(target.id, password, close)
                                                else -> update(target.id, name.trim(), scopes, close)
                                            }
                                        }) { tint ->
                                        if (form.pending) MutationSpinner(28.dp, color = tint, strokeWidth = 3.dp, scale = scale)
                                        else Text(if (creating) "Add connection" else "Save", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                                    }
                                    TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 220.dp * scale), scale, enabled = !blocked, keepFocus = true,
                                        activate = { if (creating) close() else mode = TvXtreamMode.Actions }) { tint ->
                                        Text("Cancel", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            TvXtreamMode.Delete -> {
                                Text("This removes the connection and its saved credentials. Its catalogues and live channels stop showing. Viewing history is kept.",
                                    color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                                    TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 260.dp * scale), scale, requester = initial, enabled = !blocked, keepFocus = true,
                                        activate = { remove(requireNotNull(connection).id) }) {
                                        val surface = tvSurfaceInk()
                                        Icon(Lucide.Trash2, null, Modifier.size(28.dp * scale), surface.danger); Spacer(Modifier.width(12.dp * scale))
                                        Text("Remove", color = surface.danger, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                                    }
                                    TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 220.dp * scale), scale, enabled = !blocked, keepFocus = true,
                                        activate = { mode = TvXtreamMode.Actions }) { tint ->
                                        Text("Cancel", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
    }
}

@Composable
private fun TvXtreamActions(connection: XtreamConnection, defaultLive: Boolean, editable: Boolean, keepFocus: Boolean, scale: Float,
    initial: FocusRequester, focus: TvXtreamFocusState, sync: () -> Unit, check: () -> Unit, useDefault: () -> Unit, edit: () -> Unit,
    password: () -> Unit, delete: () -> Unit, close: () -> Unit) {
    val mutations = LocalPendingMutation.current
    val target = xtreamActionTarget(connection.id)
    val pending = mutations.isPending(target)
    val failure = mutations.failure(target)
    var pressed by remember(connection.id) { mutableStateOf<TvXtreamAction?>(null) }
    LaunchedEffect(pending, failure) { if (!pending && failure == null) pressed = null }
    val checkFocus = remember(connection.id) { FocusRequester() }
    val defaultFocus = remember(connection.id) { FocusRequester() }
    val editFocus = remember(connection.id) { FocusRequester() }
    SideEffect {
        focus.bind(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Sync), initial)
        focus.bind(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Check), checkFocus)
        focus.bind(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Default), defaultFocus)
        focus.bind(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Edit), editFocus)
    }
    val showDefault = connection.scopes.enabled && connection.scopes.live &&
        (!defaultLive || (pressed == TvXtreamAction.Default && (pending || failure != null)))
    var hadDefaultAction by remember(connection.id) { mutableStateOf(showDefault) }
    var defaultFocused by remember(connection.id) { mutableStateOf(false) }
    LaunchedEffect(showDefault) {
        if (hadDefaultAction && !showDefault && (defaultFocused || focus.focused == TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Default))) {
            defaultFocused = false
            focus.returnTo(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Edit))
        }
        hadDefaultAction = showDefault
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale), scale, requester = initial,
            enabled = editable && !connection.refresh.running && !pending, keepFocus = keepFocus,
            onFocusedChanged = { focus.track(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Sync), it) },
            arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 28.dp * scale),
            activate = { pressed = TvXtreamAction.Sync; focus.noteAction(connection.id, TvXtreamAction.Sync); sync() }) { tint ->
            if (pending && pressed == TvXtreamAction.Sync) {
                MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = tint); Spacer(Modifier.width(24.dp * scale))
                Text("Syncing…", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(Lucide.RefreshCw, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(24.dp * scale))
                Text("Sync now", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
        TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale), scale, requester = checkFocus,
            enabled = editable && !pending, keepFocus = keepFocus,
            onFocusedChanged = { focus.track(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Check), it) },
            arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 28.dp * scale),
            activate = { pressed = TvXtreamAction.Check; focus.noteAction(connection.id, TvXtreamAction.Check); check() }) { tint ->
            if (pending && pressed == TvXtreamAction.Check) {
                MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = tint); Spacer(Modifier.width(24.dp * scale))
                Text("Checking…", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(Lucide.Info, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(24.dp * scale))
                Text("Check info", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showDefault) TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale), scale, requester = defaultFocus,
            enabled = editable && !pending, keepFocus = keepFocus,
            onFocusedChanged = { defaultFocused = it; focus.track(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Default), it) },
            arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 28.dp * scale),
            activate = { pressed = TvXtreamAction.Default; focus.noteAction(connection.id, TvXtreamAction.Default); useDefault() }) { tint ->
            if (pending && pressed == TvXtreamAction.Default) {
                MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = tint); Spacer(Modifier.width(24.dp * scale))
                Text("Setting default…", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            } else {
                Icon(Lucide.Star, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(24.dp * scale))
                Text("Use as default live playlist", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
        TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale), scale, requester = editFocus, enabled = editable, keepFocus = keepFocus,
            onFocusedChanged = { focus.track(TvXtreamFocusKey.Action(connection.id, TvXtreamAction.Edit), it) },
            arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 28.dp * scale), activate = edit) { tint ->
            Icon(Lucide.Pencil, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(24.dp * scale))
            Text("Edit name and content", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
        }
        TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale), scale, enabled = editable, keepFocus = keepFocus, arrangement = Arrangement.Start,
            contentPadding = PaddingValues(horizontal = 28.dp * scale), activate = password) { tint ->
            Icon(Lucide.KeyRound, null, Modifier.size(28.dp * scale), tint); Spacer(Modifier.width(24.dp * scale))
            Text("Replace password", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
        }
        TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale), scale, enabled = editable && !pending, keepFocus = keepFocus, arrangement = Arrangement.Start,
            contentPadding = PaddingValues(horizontal = 28.dp * scale), activate = delete) {
            val surface = tvSurfaceInk()
            Icon(Lucide.Trash2, null, Modifier.size(28.dp * scale), surface.danger); Spacer(Modifier.width(24.dp * scale))
            Text("Remove connection", color = surface.danger, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
        }
        connection.refresh.error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp) }
        if (failure != null) {
            MutationFailure(target, scale = scale * 1.7f, retry = false)
            TvRetryAction(target, scale, Modifier.fillMaxWidth(), onRetry = {
                val repeated = pressed ?: focus.actionFor(connection.id) ?: TvXtreamAction.Sync
                pressed = repeated
                focus.noteAction(connection.id, repeated)
                focus.retryAction(connection.id, repeated)
                mutations.retry(target)
            })
        }
        TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 220.dp * scale), scale, activate = close) { tint ->
            Text("Back", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
        }
    }
}


@Composable
private fun TvXtreamField(label: String, value: String, secret: Boolean, enabled: Boolean, keepFocus: Boolean, scale: Float,
    requester: FocusRequester?, change: (String) -> Unit) {
    TvTextField(value, change, scale, Modifier.fillMaxWidth(), label = label, placeholder = label,
        enabled = enabled, secret = secret, keepFocus = keepFocus, requester = requester)
}

@Composable
private fun TvXtreamScopeRow(label: String, checked: Boolean, enabled: Boolean, scale: Float, requester: FocusRequester?,
    activate: () -> Unit) {
    TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, requester = requester, enabled = enabled,
        arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale), activate = activate) { tint ->
        val surface = tvSurfaceInk()
        Box(Modifier.size((24 * scale).dp).clip(RoundedCornerShape(6.dp * scale))
            .background(if (checked) surface.ink else surface.wash)) {
            if (checked) Icon(Lucide.Check, null, Modifier.size((18 * scale).dp).align(Alignment.Center), tint = surface.onInk)
        }
        Spacer(Modifier.width(16.dp * scale))
        Text(label, color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.Medium)
    }
}

private val xtreamScopeRows = listOf("enabled" to "Connection enabled", "live" to "Live TV",
    "movies" to "Movies", "series" to "Series")

private fun XtreamScopes.flag(key: String): Boolean = when (key) {
    "enabled" -> enabled
    "live" -> live
    "movies" -> movies
    else -> series
}

private fun XtreamScopes.with(key: String, value: Boolean): XtreamScopes = when (key) {
    "enabled" -> copy(enabled = value)
    "live" -> copy(live = value)
    "movies" -> copy(movies = value)
    else -> copy(series = value)
}
