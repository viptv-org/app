package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import kotlinx.serialization.json.JsonObject
import org.viptv.app.components.InputPopup
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.TvAction
import org.viptv.app.components.LocalUnreadAccess
import org.viptv.app.components.TvRetryAction
import org.viptv.app.components.TvFocusAfterAnswer
import org.viptv.app.components.TvTileLabel
import org.viptv.app.components.TvTileLabelRow
import org.viptv.app.components.TvTitledScroll
import org.viptv.app.components.TvUnreadPart
import org.viptv.app.components.landAfterAnswer
import org.viptv.app.components.readsInFull
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.rememberFormSave
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.state.sourceIntegrationConfigureTarget
import org.viptv.app.state.xtreamActionTarget
import org.viptv.app.theme.Palette

@Composable
internal fun TvSourceIntegrations(snapshot: SourceIntegrationSnapshot, loaded: Boolean, busy: Boolean, error: String?,
    retry: () -> Unit, configure: (String, JsonObject, () -> Unit) -> Unit, remove: (String) -> Unit,
    scale: Float, first: FocusRequester, sidebar: FocusRequester, profileName: String?, canManage: Boolean,
    serverMode: Boolean, connections: List<XtreamConnection>?, connectionsError: String?, defaultLive: Long?, notice: String?, xtreamCanManage: Boolean, manageNote: String?,
    createXtream: (String, String, String, String, XtreamScopes, () -> Unit) -> Unit,
    updateXtream: (Long, String, XtreamScopes, () -> Unit) -> Unit, replacePassword: (Long, String, () -> Unit) -> Unit,
    sync: (Long) -> Unit, check: (Long) -> Unit, setDefault: (Long) -> Unit, removeXtream: (Long) -> Unit,
    onOpenLiveOrganize: (() -> Unit)? = null) {
    var openId by remember { mutableStateOf<Long?>(null) }
    var creating by remember { mutableStateOf(false) }
    val mutations = LocalPendingMutation.current
    val focus = rememberTvXtreamFocus()
    var editingSource by remember { mutableStateOf<SourceIntegrationSchema?>(null) }
    var deletingSource by remember { mutableStateOf<SourceIntegrationSchema?>(null) }
    val addFocus = remember { FocusRequester() }
    var asked by remember { mutableStateOf(!serverMode) }
    LaunchedEffect(serverMode) { if (serverMode) retry(); asked = true }
    val reading = busy || !asked
    val open = openId?.let { id -> connections?.find { it.id == id } }
    LaunchedEffect(connections, openId) { if (openId != null && connections != null && open == null) openId = null }
    val detailOpen = creating || open != null
    TvXtreamFocusEffect(focus, connections, detailOpen, mutations)
    if (detailOpen) {
        TvXtreamPage(open, creating, defaultLive == open?.id, busy, null, xtreamCanManage, manageNote.orEmpty(), scale,
            close = {
                val target = if (creating) TvXtreamFocusKey.Add else openId?.let { TvXtreamFocusKey.Row(it) }
                creating = false
                openId = null
                if (target != null) focus.returnTo(target)
            }, create = createXtream, update = updateXtream,
            replacePassword = replacePassword,
            sync = { id -> focus.noteAction(id, TvXtreamAction.Sync); sync(id) },
            setDefault = { id -> focus.noteAction(id, TvXtreamAction.Default); setDefault(id) },
            remove = { id ->
                focus.noteAction(id, TvXtreamAction.Remove)
                focus.remove(id, connections)
                removeXtream(id)
                creating = false
                openId = null
            }, check = { id -> focus.noteAction(id, TvXtreamAction.Check); check(id) }, focus = focus)
        return
    }
    val sources = snapshot.schemas.filterNot { serverMode && it.plugin_id.isXtreamPlugin() }
    val accounts = sourceListState(connections?.size, reading, connectionsError)
    val unread = LocalUnreadAccess.current.sources
    val sourcesOpenThePage = !serverMode || accounts == SourceListState.None && !xtreamCanManage && unread == null
    TvTitledScroll(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp * scale)) {
        Text("Source integrations", fontSize = (40 * scale).sp, letterSpacing = (-0.8f * scale).sp, fontWeight = FontWeight.Bold)
        if (!serverMode) {
            Text("This device keeps its sources locally.", color = Palette.secondary, fontSize = (22 * scale).sp)
        }
        if (serverMode) {
            Text("IPTV & Xtream accounts", fontSize = (30 * scale).sp, fontWeight = FontWeight.Bold)
            Text("Live TV, movies and series from your provider logins.", color = Palette.secondary, fontSize = (22 * scale).sp)
            notice?.let { Text(it, color = Palette.secondary, fontSize = (22 * scale).sp) }
            if (connectionsError == null && unread == null) settingsGateMessage(xtreamCanManage, manageNote, null)?.let {
                Text(it.text, color = Palette.tertiary, fontSize = (22 * scale).sp)
            }
            run {
                val list = connections.orEmpty()
                val state = accounts
                val unreadFocus = remember { FocusRequester() }
                TvUnreadPart(unread, scale, requester = if (state == SourceListState.None) first else unreadFocus, left = sidebar) {
                    landAfterAnswer(first, sidebar)
                }
                var onRetry by remember { mutableStateOf(false) }
                var onAdd by remember { mutableStateOf(false) }
                TvFocusAfterAnswer(state, waiting = state == SourceListState.Loading, first = first, section = sidebar, replaced = onRetry || onAdd)
                TvSourceListStatus(state, xtreamListCopy, connectionsError, busy, retry, scale,
                    requester = first, left = sidebar, retryFocused = { onRetry = it }) {
                    ListRowSkeleton(rows = 2, artwork = 30.dp * scale, artworkRatio = 1f, gap = 16.dp * scale, scale = scale,
                        artworkGap = 20.dp * scale, card = SkeletonCard(12.dp * scale, PaddingValues(horizontal = 24.dp * scale), height = 110.dp * scale))
                }
                list.forEachIndexed { index, connection ->
                    val own = remember(connection.id) { FocusRequester() }
                    val requester = if (index == 0 && !state.retryable) first else own
                    SideEffect { focus.bind(TvXtreamFocusKey.Row(connection.id), requester) }
                    val target = xtreamActionTarget(connection.id)
                    val failure = mutations.failure(target)
                    var focused by remember { mutableStateOf(false) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                        TvAction(Modifier.fillMaxWidth().heightIn(min = 110.dp * scale), scale, requester = requester,
                            left = sidebar, ring = false, background = Palette.surface,
                            arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale),
                            enabled = !busy, keepFocus = true,
                            onFocusedChanged = { focused = it; focus.track(TvXtreamFocusKey.Row(connection.id), it) },
                            activate = { openId = connection.id }) { tint ->
                            Icon(Lucide.Server, null, Modifier.size(30.dp * scale), tint)
                            Spacer(Modifier.width(20.dp * scale))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                                TvTileLabelRow(
                                    labels = listOfNotNull(
                                        TvTileLabel(connection.name, color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold,
                                            modifier = Modifier.readsInFull(focused)),
                                        if (defaultLive == connection.id) TvTileLabel("Default live", color = tint.copy(alpha = .7f), fontSize = (18 * scale).sp) else null,
                                        if (connection.filterAdult) TvTileLabel("XXX filtered", color = tint.copy(alpha = .7f), fontSize = (18 * scale).sp) else null,
                                    ),
                                    scale = scale,
                                    gap = 10.dp * scale,
                                )
                                Text(xtreamStatusLabel(connection) + " · " + xtreamScopeSummary(connection.scopes),
                                    Modifier.readsInFull(focused), color = tint.copy(alpha = 0.75f), fontSize = (20 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                xtreamCountsLabel(connection.refresh.counts)?.let {
                                    Text(it, Modifier.readsInFull(focused), color = tint.copy(alpha = 0.65f), fontSize = (18 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Icon(Lucide.ChevronRight, null, Modifier.size(24.dp * scale), tint)
                        }
                        if (failure != null) {
                            MutationFailure(target, Modifier.padding(horizontal = 24.dp * scale), scale = scale * 1.7f, retry = false)
                            TvRetryAction(target, scale, Modifier.fillMaxWidth().padding(horizontal = 24.dp * scale),
                                onRetry = { focus.retryFromList(connection.id, connections, mutations) })
                        }
                    }
                }
                if (xtreamCanManage) {
                    val addRequester = if (list.isEmpty() && !state.retryable && state != SourceListState.Loading) first else addFocus
                    SideEffect { focus.bind(TvXtreamFocusKey.Add, addRequester) }
                    TvAction(Modifier.fillMaxWidth().heightIn(min = 88.dp * scale).focusRequester(addRequester), scale, ring = false,
                        enabled = !busy, keepFocus = true,
                        onFocusedChanged = { onAdd = it && list.isEmpty(); focus.track(TvXtreamFocusKey.Add, it) },
                        arrangement = Arrangement.Start,
                        contentPadding = PaddingValues(horizontal = 24.dp * scale), activate = { creating = true }) { tint ->
                    Box(Modifier.size(54.dp * scale).background(tint.copy(alpha = .1f), RoundedCornerShape(12.dp * scale)),
                        contentAlignment = Alignment.Center) { Icon(Lucide.Plus, null, Modifier.size(28.dp * scale), tint) }
                    Spacer(Modifier.width(18.dp * scale))
                    Text("Add Xtream account", color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
                }
                }
                if (xtreamCanManage && onOpenLiveOrganize != null) TvAction(Modifier.fillMaxWidth().heightIn(min = 88.dp * scale), scale,
                    left = sidebar, ring = false, background = Palette.surface, enabled = !busy,
                    arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale),
                    activate = onOpenLiveOrganize) { tint ->
                    Box(Modifier.size(54.dp * scale).background(tint.copy(alpha = .1f), RoundedCornerShape(12.dp * scale)),
                        contentAlignment = Alignment.Center) { Icon(Lucide.SlidersHorizontal, null, Modifier.size(28.dp * scale), tint) }
                    Spacer(Modifier.width(18.dp * scale))
                    Text("Manage Live TV categories & lineups", color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(8.dp * scale))
        }
        Text("M3U playlists & VIPTV Sources", fontSize = (30 * scale).sp, fontWeight = FontWeight.Bold)
        Text("Playlists and metadata providers for this profile.", color = Palette.secondary, fontSize = (22 * scale).sp)
        TvSourceIntegrationList(snapshot.copy(schemas = sources), loaded, reading, error, retry, { editingSource = it }, { deletingSource = it },
            scale, first = first.takeIf { sourcesOpenThePage }, left = sidebar, profileName = profileName, canManage = canManage, showHeading = false)
    }
    editingSource?.let { schema ->
        val form = rememberFormSave(sourceIntegrationConfigureTarget(schema.plugin_id))
        InputPopup(onDismissRequest = { if (!form.pending) editingSource = null }) {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvSourceIntegrationPage(schema, form.pending, form.failure, { if (!form.pending) editingSource = null }, { configuration ->
                    form.sent()
                    configure(schema.plugin_id, configuration) {
                        if (editingSource?.plugin_id == schema.plugin_id) editingSource = null
                    }
                }, scale, profileName, null)
            }
        }
    }
    deletingSource?.let { target ->
        TvSourceRemoveConfirmation(target, profileName, busy, scale,
            confirm = { target.connection_id?.let(remove); deletingSource = null },
            dismiss = { if (!busy) deletingSource = null })
    }
}
