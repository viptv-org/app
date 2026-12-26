package org.viptv.app.features.settings

import androidx.compose.foundation.background
import org.viptv.app.components.SecureWindow
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.CircleCheck
import com.composables.icons.lucide.Info
import com.composables.icons.lucide.List
import com.composables.icons.lucide.Lock
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Puzzle
import com.composables.icons.lucide.SlidersHorizontal
import com.composables.icons.lucide.Trash2
import com.composables.icons.lucide.Tv
import kotlinx.serialization.json.JsonObject
import org.viptv.app.components.InputPopup
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusAfterAnswer
import org.viptv.app.components.TvRetryAction
import org.viptv.app.components.TvScrollColumn
import org.viptv.app.components.TvTileLabel
import org.viptv.app.components.TvTileLabelRow
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.pageRow
import org.viptv.app.components.readsInFull
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.components.TvTextField
import org.viptv.app.components.scrollsAsOne
import org.viptv.app.components.tvPagePadding
import org.viptv.app.components.tvFocusOutline
import org.viptv.app.components.tvReadingStop
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.state.sourceIntegrationTarget
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.SkeletonCard

@Composable
internal fun TvSourceIntegrationPage(schema: SourceIntegrationSchema, busy: Boolean, error: String?,
    back: () -> Unit, save: (JsonObject) -> Unit, scale: Float, profileName: String? = null, origin: String? = null) {
    SecureWindow()
    val values = remember(schema.plugin_id) { mutableStateMapOf<String, String>() }
    var selected by remember(schema.plugin_id) { mutableStateOf(schema.initialProviders()) }
    var hideAdult by remember(schema.plugin_id) { mutableStateOf(true) }
    val shown = remember(schema.plugin_id) { mutableStateMapOf<String, Boolean>() }
    val fieldFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(schema.plugin_id) { fieldFocus.requestFocus() }

    Column(Modifier.fillMaxSize().tvPagePadding(scale)) {
        Text("Source integrations", color = Palette.secondary, fontSize = (24 * scale).sp)
        Spacer(Modifier.height(8.dp * scale))
        Text(schema.name, fontSize = (56 * scale).sp, lineHeight = (64 * scale).sp,
            letterSpacing = (-1.12f * scale).sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp * scale))
        Text(schema.provider_choices.size.let { count ->
            if (count > 0) "${sourceIntegrationRole(schema.plugin_id)} from up to ${schema.maximum_providers} providers. Applies to ${profileName?.let { "$it’s" } ?: "this"} profile only."
            else "${sourceIntegrationRole(schema.plugin_id)}. Applies to ${profileName?.let { "$it’s" } ?: "this"} profile only."
        }, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
        error?.let {
            Spacer(Modifier.height(10.dp * scale))
            Text("Nothing was saved. $it", color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        }
        Spacer(Modifier.height(24.dp * scale))
        Row(Modifier.fillMaxWidth()) {
            TvScrollColumn(scale, Modifier.width(820.dp * scale)) {
                schema.credential_fields.forEach { field ->
                    Column(Modifier.scrollsAsOne()) {
                        TvTileLabelRow(
                            labels = listOfNotNull(
                                TvTileLabel(field.label, color = Palette.text, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold),
                                when {
                                    schema.keepsSaved(field) -> TvTileLabel(KEEP_SAVED_HINT, color = Palette.tertiary, fontSize = (20 * scale).sp)
                                    field.required -> TvTileLabel("Required", color = Palette.tertiary, fontSize = (20 * scale).sp)
                                    else -> null
                                },
                            ),
                            scale = scale,
                            gap = 16.dp * scale,
                        )
                        Spacer(Modifier.height(10.dp * scale))
                        val requester = if (field.id == schema.credential_fields.firstOrNull()?.id) fieldFocus else remember { FocusRequester() }
                        val raw = values[field.id].orEmpty()
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
                            TvTextField(raw, { values[field.id] = it.take(512) }, scale, Modifier.weight(1f),
                                placeholder = field.label, enabled = !busy, secret = field.secret && shown[field.id] != true,
                                requester = requester)
                            if (field.secret && raw.isNotEmpty()) TvAction(Modifier.heightIn(min = 72.dp * scale), scale, enabled = !busy, keepFocus = true,
                                activate = { shown[field.id] = shown[field.id] != true }) { tint ->
                                Text(if (shown[field.id] == true) "Hide" else "Show", color = tint, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp * scale))
                }
                if (schema.supportsAdultFilter()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale).clip(RoundedCornerShape(14.dp * scale))
                        .background(Color.White.copy(alpha = 0.06f)).padding(horizontal = 24.dp * scale, vertical = 6.dp * scale),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                        Box(Modifier.size((24 * scale).dp).clip(RoundedCornerShape(6.dp * scale))
                            .background(if (hideAdult) Palette.text else Color.White.copy(alpha = 0.12f))) {
                            if (hideAdult) Icon(Lucide.Check, null, Modifier.size((18 * scale).dp).align(Alignment.Center), tint = Palette.background)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Hide adult / XXX content", fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
                            Text("Hides adult channels and titles from this playlist.", color = Palette.secondary, fontSize = (20 * scale).sp)
                        }
                        org.viptv.app.components.TvAction(Modifier.heightIn(min = 60.dp * scale).widthIn(min = 160.dp * scale), scale, enabled = !busy,
                            activate = { hideAdult = !hideAdult }) { tint -> Text(if (hideAdult) "On" else "Off", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold) }
                    }
                    Spacer(Modifier.height(24.dp * scale))
                }
                if (origin != null) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp * scale)).background(Color.White.copy(alpha = 0.06f))
                        .padding(24.dp * scale), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(88.dp * scale).clip(RoundedCornerShape(10.dp * scale)).background(Color.White),
                            contentAlignment = Alignment.Center) {
                            androidx.compose.foundation.Image(io.github.alexzhirkevich.qrose.rememberQrCodePainter(origin.trimEnd('/') + "/tv/"),
                                "Open this page on your phone", Modifier.size(72.dp * scale))
                        }
                        Spacer(Modifier.width(24.dp * scale))
                        Column {
                            Text("Long key? Type it on your phone", fontSize = (24 * scale).sp, fontWeight = FontWeight.Bold)
                            Text("or open ${origin.removePrefix("https://")}/tv on a phone or computer", color = Palette.secondary, fontSize = (20 * scale).sp)
                        }
                    }
                }
            }
            Spacer(Modifier.width(84.dp * scale))
            TvScrollColumn(scale, Modifier.weight(1f)) {
                if (schema.provider_choices.isNotEmpty()) {
                    val recommended = schema.recommendedProviders()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                        Text("Providers", fontSize = (32 * scale).sp, fontWeight = FontWeight.Bold)
                        Text("${selected.size} of ${schema.maximum_providers}", color = Palette.secondary, fontSize = (24 * scale).sp)
                        if (recommended.isNotEmpty()) {
                            Spacer(Modifier.weight(1f))
                            TvAction(Modifier.heightIn(min = 52.dp * scale).widthIn(min = 240.dp * scale), scale,
                                enabled = !busy && selected != recommended, keepFocus = true, activate = { selected = recommended }) { tint ->
                                Text("Use recommended", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp * scale))
                    Text(when {
                        selected.isEmpty() && recommended.isNotEmpty() -> "No providers selected. Saving uses the recommended set."
                        recommended.isNotEmpty() -> "Pick up to ${schema.maximum_providers}. Recommended providers are selected by default; Anime marks anime-only providers."
                        else -> "Pick up to ${schema.maximum_providers}."
                    }, color = Palette.tertiary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
                    Spacer(Modifier.height(24.dp * scale))
                    schema.provider_choices.chunked(3).forEach { chunk ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                            chunk.forEach { provider ->
                                val chosen = provider.id in selected
                                val info = provider.providerInfo()
                                var focused by remember { mutableStateOf(false) }
                                Row(Modifier.weight(1f).heightIn(min = 76.dp * scale).fillMaxHeight()
                                    .onFocusLook { focused = it }
                                    .tvFocusOutline(focused && !busy, 10.dp * scale, scale, width = 3.dp)
                                    .clip(RoundedCornerShape(10.dp * scale))
                                    .background(if (chosen) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f))
                                    .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = !busy, shape = RoundedCornerShape(10.dp * scale)) {
                                        selected = if (chosen) selected - provider.id
                                            else if (selected.size < schema.maximum_providers) selected + provider.id else selected
                                    }
                                    .padding(horizontal = 14.dp * scale, vertical = 8.dp * scale),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
                                    Box(Modifier.size((24 * scale).dp).clip(RoundedCornerShape(6.dp * scale))
                                        .background(if (chosen) Palette.text else Color.White.copy(alpha = 0.12f))) {
                                        if (chosen) Icon(Lucide.Check, null, Modifier.size((18 * scale).dp).align(Alignment.Center), tint = Palette.background)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(provider.label, Modifier.readsInFull(focused), fontSize = (21 * scale).sp, lineHeight = (26 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        TvTileLabelRow(
                                            labels = listOfNotNull(
                                                TvTileLabel(info.category.label,
                                                    color = if (info.category == SourceProviderCategory.Anime) Palette.tertiary else Palette.secondary,
                                                    fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp),
                                                if (info.recommended) TvTileLabel("Recommended", color = Palette.accent,
                                                    fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp) else null,
                                            ),
                                            scale = scale,
                                        )
                                    }
                                }
                            }
                            repeat(3 - chunk.size) { Spacer(Modifier.weight(1f)) }
                        }
                        Spacer(Modifier.height(12.dp * scale))
                    }
                    Spacer(Modifier.height(20.dp * scale))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                    TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 280.dp * scale), scale, primary = true, enabled = !busy, keepFocus = true, activate = {
                        if (!busy) save(schema.configuration(values, selected, hideAdult))
                    }) { tint ->
                        if (busy) androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp * scale), color = tint, strokeWidth = 3.dp * scale)
                        else Text("Save", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                    TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 220.dp * scale), scale, requester = cancelFocus, enabled = !busy, keepFocus = true, activate = back) { tint ->
                        Text("Cancel", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(20.dp * scale))
                Text("Saved values are never shown again. To change one, enter a new value.", color = Palette.tertiary, fontSize = (22 * scale).sp)
            }
        }
    }
}

@Composable
internal fun TvSourceIntegrationList(snapshot: SourceIntegrationSnapshot, loaded: Boolean, busy: Boolean, error: String?,
    retry: () -> Unit, configure: (SourceIntegrationSchema) -> Unit, remove: (SourceIntegrationSchema) -> Unit,
    scale: Float, first: FocusRequester? = null, left: FocusRequester? = null, profileName: String? = null,
    canManage: Boolean = true, showHeading: Boolean = true) {
    if (showHeading) {
        Text("Source integrations", fontSize = (40 * scale).sp, letterSpacing = (-0.8f * scale).sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(34.dp * scale))
    }
    val state = sourceListState(snapshot.schemas.size.takeIf { loaded || it > 0 }, busy, error)
    val own = remember { FocusRequester() }
    val target = first ?: own
    var onRetry by remember { mutableStateOf(false) }
    TvFocusAfterAnswer(state, waiting = state == SourceListState.Loading, first = target, section = left, replaced = onRetry, opensPage = first != null)
    if (state != SourceListState.Shown) {
        TvSourceListStatus(state, playlistListCopy, error, busy, retry, scale,
            requester = target, left = left, retryFocused = { onRetry = it }) {
            ListRowSkeleton(rows = 2, artwork = 64.dp * scale, artworkRatio = 1f, gap = 16.dp * scale, scale = scale,
                artworkGap = 24.dp * scale, artworkRadius = 14.dp * scale, card = SkeletonCard(16.dp * scale,
                    PaddingValues(start = 28.dp * scale, end = 28.dp * scale, top = 24.dp * scale, bottom = 20.dp * scale),
                    height = 184.dp * scale, color = Color.White.copy(alpha = 0.06f), alignment = Alignment.Top))
        }
        Spacer(Modifier.height(16.dp * scale))
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
        snapshot.schemas.forEachIndexed { index, schema ->
            val configured = schema.connection_id != null
            val available = schema.runtime_enabled
            val ready = available && schema.state == "Ready"
            TvSourceIntegrationCard(schema, scale, enabled = available && !busy,
                alpha = if (available) 1f else 0.55f,
                requester = if (index == 0 && !state.retryable) target else null, left = left,
                configure = { configure(schema) },
                remove = if (configured) ({ remove(schema) }) else null, canManage = canManage)
        }
    }
    Spacer(Modifier.height(28.dp * scale))
    Text("Applies to ${profileName?.let { "$it\u2019s" } ?: "this"} profile only. Saved values are never shown again. To change one, enter a new value.",
        color = Palette.tertiary, fontSize = (22 * scale).sp)
}

@Composable
private fun TvSourceIntegrationCard(schema: SourceIntegrationSchema, scale: Float, enabled: Boolean, alpha: Float,
    requester: FocusRequester?, left: FocusRequester? = null, configure: () -> Unit, remove: (() -> Unit)?,
    canManage: Boolean = true) {
    val configured = schema.connection_id != null
    val available = schema.runtime_enabled
    val ready = available && schema.state == "Ready"
    val changeable = available && canManage
    val mutations = LocalPendingMutation.current
    val removal = sourceIntegrationTarget(schema.connection_id.orEmpty())
    val removing = mutations.isPending(removal)
    val removeButton = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val keyboardFocus = isKeyboardFocusVisible()
    val focused = hasFocus && keyboardFocus
    Column(Modifier.pageRow().revealedOnFailure(removal).fillMaxWidth().heightIn(min = 160.dp * scale).onFocusChanged { hasFocus = it.hasFocus }
        .then(if (changeable) Modifier else Modifier.tvReadingStop(16.dp * scale, scale, requester, left)).graphicsLayer { this.alpha = alpha }
        .clip(RoundedCornerShape(16.dp * scale))
        .background(if (available) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.03f))
        .padding(start = 28.dp * scale, end = 28.dp * scale, top = 24.dp * scale, bottom = 20.dp * scale),
        verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.size(64.dp * scale).clip(RoundedCornerShape(14.dp * scale)).background(Color.White.copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center) {
                Icon(sourceIntegrationIcon(schema.plugin_id), null, Modifier.size(32.dp * scale))
            }
            Spacer(Modifier.width(24.dp * scale))
            Column(Modifier.weight(1f)) {
                Text(schema.name, Modifier.readsInFull(focused), fontSize = (28 * scale).sp, lineHeight = (34 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp * scale))
                Text(sourceIntegrationRole(schema.plugin_id), Modifier.readsInFull(focused), color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                when {
                    ready -> Icon(Lucide.CircleCheck, null, Modifier.size(24.dp * scale), tint = Palette.body)
                    available -> Box(Modifier.size(10.dp * scale).clip(RoundedCornerShape(5.dp * scale)).background(Palette.accent))
                    else -> Icon(Lucide.Info, null, Modifier.size(24.dp * scale), tint = Palette.tertiary)
                }
                Text(
                    when {
                        ready -> "Ready"
                        available -> "Needs configuration"
                        else -> "Unavailable on this connection"
                    },
                    fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold,
                    color = when {
                        ready -> Palette.body
                        available -> Palette.text
                        else -> Palette.tertiary
                    })
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            if (configured) {
                Row(Modifier.heightIn(min = 32.dp * scale).clip(RoundedCornerShape(6.dp * scale))
                    .border(1.5.dp * scale, Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp * scale))
                    .padding(horizontal = 10.dp * scale), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                    Icon(Lucide.Lock, null, Modifier.size(18.dp * scale))
                    Text("Saved", fontSize = (18 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.body)
                }
            }
            Text(sourceIntegrationDetail(schema), Modifier.weight(1f).readsInFull(focused), color = Palette.secondary, fontSize = (22 * scale).sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (changeable) {
                if (configured) {
                    TvAction(Modifier.heightIn(min = 60.dp * scale).widthIn(min = 210.dp * scale), scale, primary = true,
                        requester = requester, left = left, ring = false, enabled = enabled && !removing, keepFocus = true, activate = configure) { tint ->
                        Icon(Lucide.Pencil, null, Modifier.size(24.dp * scale), tint = tint)
                        Spacer(Modifier.width(12.dp * scale))
                        Text("Replace", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                    remove?.let { onRemove ->
                        TvAction(Modifier.heightIn(min = 60.dp * scale).widthIn(min = 210.dp * scale), scale, requester = removeButton, left = left, ring = false,
                            enabled = enabled && !removing, keepFocus = true, activate = onRemove) { _ ->
                            val danger = tvSurfaceInk().danger
                            if (removing) MutationSpinner(24.dp, color = danger, strokeWidth = 3.dp, scale = scale)
                            else Icon(Lucide.Trash2, null, Modifier.size(24.dp * scale), tint = danger)
                            Spacer(Modifier.width(12.dp * scale))
                            Text(if (removing) "Removing…" else "Remove", color = danger, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    TvAction(Modifier.heightIn(min = 60.dp * scale).widthIn(min = 240.dp * scale), scale, requester = requester,
                        left = left, ring = false, enabled = enabled, keepFocus = true, activate = configure) { tint ->
                        Icon(Lucide.SlidersHorizontal, null, Modifier.size(24.dp * scale), tint = tint)
                        Spacer(Modifier.width(12.dp * scale))
                        Text("Configure", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (changeable) {
            MutationFailure(removal, scale = scale * 1.7f, retry = false)
            TvRetryAction(removal, scale, Modifier.fillMaxWidth(), left = left) { removeButton.requestFocus(); mutations.retry(removal) }
        }
    }
}

private fun sourceIntegrationRole(pluginId: String): String = when {
    pluginId.contains("xtream", true) -> "Live channels and guide"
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
    pluginId.contains("xtream", true) -> "This server doesn’t accept Xtream accounts"
    else -> "This server doesn’t include this provider runtime"
}

@Composable
private fun sourceIntegrationIcon(pluginId: String) = when {
    pluginId.contains("xtream", true) -> Lucide.Tv
    pluginId.contains("m3u", true) || pluginId.contains("playlist", true) -> Lucide.List
    else -> Lucide.Puzzle
}

@Composable
internal fun TvSourceRemoveConfirmation(schema: SourceIntegrationSchema, profileName: String?, busy: Boolean,
    scale: Float, confirm: () -> Unit, dismiss: () -> Unit) {
    val initial = remember { FocusRequester() }
    val fields = schema.credential_fields.map { it.label.lowercase() }
    val what = when {
        fields.isEmpty() -> "saved settings"
        fields.size == 1 -> fields.first()
        else -> fields.dropLast(1).joinToString(", ") + " and " + fields.last()
    }
    InputPopup(onDismissRequest = dismiss) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .78f)), contentAlignment = Alignment.Center) {
            Column(Modifier.width(860.dp * scale).clip(RoundedCornerShape(24.dp * scale)).background(Palette.raised)
                .padding(48.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                Text("Remove ${schema.name}?", fontSize = (44 * scale).sp, lineHeight = (50 * scale).sp,
                    letterSpacing = (-0.88f * scale).sp, fontWeight = FontWeight.Bold)
                Text("The $what ${if (fields.size == 1) "is" else "are"} deleted from ${profileName?.let { "$it\u2019s" } ?: "this"} profile. " +
                    "Content from this provider stops showing until you set it up again. Nothing else on the account changes.",
                    fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp, color = Palette.secondary)
                Row(Modifier.padding(top = 18.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                    TvAction(Modifier.widthIn(min = 240.dp * scale).heightIn(min = 72.dp * scale), scale, primary = true, requester = initial,
                        enabled = !busy, keepFocus = true, activate = dismiss) { tint ->
                        Text("Cancel", color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                    TvAction(Modifier.widthIn(min = 260.dp * scale).heightIn(min = 72.dp * scale), scale, enabled = !busy, keepFocus = true, activate = confirm) {
                        val danger = tvSurfaceInk().danger
                        Icon(Lucide.Trash2, null, Modifier.size(28.dp * scale), danger); Spacer(Modifier.width(12.dp * scale))
                        Text("Remove", color = danger, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        LaunchedEffect(Unit) { initial.requestFocus() }
    }
}
