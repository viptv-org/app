package org.viptv.app.features.entry

import org.viptv.app.components.FocusLazyRow as LazyRow
import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.connection.Profile
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.theme.Palette
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFailureMessage
import org.viptv.app.components.dashedOutline

@Composable
internal fun TvProfiles(profiles: List<Profile>, busy: Boolean, error: String?, local: Boolean, managing: Boolean,
    select: (String) -> Unit, edit: (String) -> Unit, manage: () -> Unit, done: () -> Unit, add: () -> Unit,
    unavailable: Set<String> = emptySet(), note: String? = null, noteColor: Color = Palette.secondary, canCreate: Boolean = local,
    changeServer: (() -> Unit)? = null) {
    val first = remember { FocusRequester() }; val manageFocus = remember { FocusRequester() }
    val serverFocus = remember { FocusRequester() }
    val below = if (local) manageFocus else serverFocus.takeIf { changeServer != null }
    var onServer by remember { mutableStateOf(false) }
    var leftTile by remember { mutableStateOf<FocusRequester?>(null) }
    val arrivals = remember { mutableMapOf<String, Animatable<Float, AnimationVector1D>>() }
    val entry = profiles.indexOfFirst { it.id !in unavailable }
    var firstPlaced by remember(profiles.getOrNull(entry)?.id, managing, local) { mutableStateOf(false) }
    LaunchedEffect(firstPlaced, managing, local, busy) {
        if (firstPlaced && !busy && !onServer) {
            // LazyRow composes its children during layout, after the parent effect; wait for the enabled focus node to be attached before entering it.
            withFrameNanos { }
            first.requestFocus()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        androidx.compose.runtime.CompositionLocalProvider(org.viptv.app.components.LocalTvScale provides scale) {
        val cardSize = 200.dp * scale
        val count = profiles.size + if (canCreate) 1 else 0
        Text(if (managing) "Manage profiles" else "Who's watching?",
            Modifier.align(Alignment.TopCenter).padding(top = 220.dp * scale),
            fontSize = (56 * scale).sp, letterSpacing = (-1.12f * scale).sp, lineHeight = (64.4f * scale).sp, fontWeight = FontWeight.Bold)
        note?.let { Text(it, Modifier.align(Alignment.TopCenter).padding(top = 304.dp * scale), color = noteColor,
            fontSize = (28 * scale).sp, lineHeight = (34 * scale).sp) }
        LazyRow(Modifier.align(Alignment.TopCenter).padding(top = 380.dp * scale)
            .widthIn(max = cardSize * count + 56.dp * scale * (count - 1).coerceAtLeast(0) + 8.dp * scale),
            horizontalArrangement = Arrangement.spacedBy(56.dp * scale), contentPadding = PaddingValues(horizontal = 4.dp * scale)) {
            itemsIndexed(profiles, key = { _, profile -> profile.id }) { index, profile ->
                val tile = remember { FocusRequester() }
                DisposableEffect(tile) { onDispose { if (leftTile === tile) leftTile = null } }
                val available = profile.id !in unavailable
                TvProfileItem(profile.name, profile.locked && !managing, cardSize, scale,
                    (if (index == entry) Modifier.focusRequester(first).onGloballyPositioned { firstPlaced = true } else Modifier)
                        .focusRequester(tile).focusProperties { if (below != null) down = below }
                        .onFocusChanged { if (it.isFocused) leftTile = tile }
                        .then(tvProfileArrival("profile:${profile.id}", index, scale, arrivals))
                        .alpha(if (available) 1f else UnavailableProfileAlpha), !busy,
                    { if (managing) edit(profile.id) else select(profile.id) }) {
                    ProfileAvatar(profile, cardSize, 28.dp * scale)
                }
            }
            if (canCreate) item {
                val canAdd = !busy && profiles.size < ProfileLimit
                val tile = remember { FocusRequester() }
                DisposableEffect(tile) { onDispose { if (leftTile === tile) leftTile = null } }
                TvProfileItem("Add a profile", false, cardSize, scale, (if (profiles.isEmpty()) Modifier.focusRequester(first).onGloballyPositioned { firstPlaced = true } else Modifier)
                    .focusRequester(tile).focusProperties { down = manageFocus }
                    .onFocusChanged { if (it.isFocused) leftTile = tile }
                    .then(tvProfileArrival("add", profiles.size, scale, arrivals)), canAdd, add) {
                    Box(Modifier.size(cardSize).clip(RoundedCornerShape(28.dp * scale))
                        .background(Color.White.copy(alpha = .08f), RoundedCornerShape(28.dp * scale))
                        .dashedOutline(Color.White.copy(alpha = if (canAdd) .22f else .10f), 2.dp * scale, 28.dp * scale),
                        contentAlignment = Alignment.Center) {
                        Icon(Lucide.Plus, null, Modifier.size(64.dp * scale), tint = if (canAdd) Palette.secondary else Palette.tertiary)
                    }
                }
            }
        }
        if (below != null) Row(Modifier.align(Alignment.TopCenter).padding(top = 780.dp * scale), horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
            if (local) TvAction(Modifier.widthIn(min = 300.dp * scale).heightIn(min = 72.dp * scale).focusProperties { up = leftTile ?: first }, scale,
                requester = manageFocus, activate = if (managing) done else manage, enabled = !busy, keepFocus = true, background = Color.White.copy(alpha = .16f)) {
                Icon(Lucide.Pencil, null, Modifier.size(28.dp * scale), it); Spacer(Modifier.width(12.dp * scale))
                Text(if (managing) "Done" else "Manage profiles", color = it, fontSize = (26 * scale).sp,
                    lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
            }
            changeServer?.let { change ->
                TvAction(Modifier.widthIn(min = 300.dp * scale).heightIn(min = 72.dp * scale).focusProperties { up = leftTile ?: first }
                    .onFocusChanged { onServer = it.isFocused }, scale,
                    requester = serverFocus, activate = change, background = Color.White.copy(alpha = .16f)) {
                    Text(CHANGE_SERVER, color = it, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        error?.let { TvFailureMessage(it, scale, Modifier.align(Alignment.BottomCenter).padding(24.dp)) }
    }
    }
}
