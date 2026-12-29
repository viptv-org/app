package org.viptv.app.features.entry

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFailureMessage
import org.viptv.app.components.TvFocusScroll
import org.viptv.app.components.TvRequestedFocus
import org.viptv.app.components.TvScrollColumn
import org.viptv.app.components.dashedOutline
import org.viptv.app.components.motionSpec
import org.viptv.app.connection.Profile
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.theme.Palette

private const val CenteredProfileLimit = 5

@Composable
internal fun TvProfiles(profiles: List<Profile>, busy: Boolean, error: String?, local: Boolean, managing: Boolean,
    select: (String) -> Unit, edit: (String) -> Unit, manage: () -> Unit, done: () -> Unit, add: () -> Unit,
    unavailable: Set<String> = emptySet(), note: String? = null, noteColor: Color = Palette.secondary, canCreate: Boolean = local,
    changeServer: (() -> Unit)? = null) {
    val manageFocus = remember { FocusRequester() }
    val serverFocus = remember { FocusRequester() }
    val below = if (local) manageFocus else serverFocus.takeIf { changeServer != null }
    val count = profiles.size + if (canCreate) 1 else 0
    val overflow = count > CenteredProfileLimit
    val canAdd = canCreate && profiles.size < ProfileLimit
    val stops = profiles.size + if (canAdd) 1 else 0
    val tiles = remember(profiles.map { it.id }, canCreate) { List(count) { FocusRequester() } }
    val entry = profiles.indexOfFirst { it.id !in unavailable }.coerceAtLeast(0)
    val first = tiles.getOrNull(entry)
    var selected by remember(tiles, entry) { mutableIntStateOf(entry) }
    var onServer by remember { mutableStateOf(false) }
    TvRequestedFocus((first ?: below).takeUnless { onServer }, first to managing, enabled = !busy)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = minOf(maxWidth / 1920.dp, maxHeight / 1080.dp)
        val cardSize = 200.dp * scale
        CompositionLocalProvider(LocalTvScale provides scale) {
            TvScrollColumn(scale, Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.padding(top = 220.dp * scale).heightIn(min = 160.dp * scale)
                    .padding(horizontal = 96.dp * scale), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (managing) "Manage profiles" else "Who's watching?",
                        fontSize = (56 * scale).sp, letterSpacing = (-1.12f * scale).sp,
                        lineHeight = (64.4f * scale).sp, fontWeight = FontWeight.Bold)
                    note?.let {
                        Text(it, Modifier.padding(top = 20.dp * scale), color = noteColor,
                            fontSize = (28 * scale).sp, lineHeight = (34 * scale).sp, textAlign = TextAlign.Center)
                    }
                }
                ProfileStrip(count, selected, scale) {
                    tiles.forEachIndexed { index, tile ->
                        key(tile) {
                            val modifier = Modifier.focusRequester(tile).focusProperties {
                                if (below != null) down = below
                                if (index == 0) start = FocusRequester.Cancel
                                if (index == stops - 1) end = FocusRequester.Cancel
                            }.onFocusChanged { if (it.isFocused) selected = index }
                            val profile = profiles.getOrNull(index)
                            if (profile == null) {
                                AddTvProfile(modifier, scale, cardSize, !busy && canAdd, add)
                            } else {
                                TvProfileItem(profile.name, profile.locked && !managing, cardSize, scale,
                                    modifier.alpha(if (profile.id in unavailable) UnavailableProfileAlpha else 1f), !busy,
                                    { if (managing) edit(profile.id) else select(profile.id) }) {
                                    ProfileAvatar(profile, cardSize, 28.dp * scale)
                                }
                            }
                        }
                    }
                }
                if (overflow) ProfilePosition(stops, selected, scale)
                if (below != null) {
                    Row(Modifier.padding(top = (if (overflow) 36 else 86).dp * scale),
                        horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                        val button = Modifier.widthIn(min = 300.dp * scale).heightIn(min = 72.dp * scale)
                            .focusProperties { up = tiles.getOrNull(selected) ?: FocusRequester.Cancel }
                        if (local) TvAction(button, scale, requester = manageFocus, activate = if (managing) done else manage,
                            enabled = !busy, keepFocus = true, background = Color.White.copy(alpha = .16f)) {
                            Icon(Lucide.Pencil, null, Modifier.size(28.dp * scale), it)
                            Spacer(Modifier.width(12.dp * scale))
                            Text(if (managing) "Done" else "Manage profiles", color = it, fontSize = (26 * scale).sp,
                                lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                        }
                        changeServer?.let { change ->
                            TvAction(button.onFocusChanged { onServer = it.isFocused }, scale,
                                requester = serverFocus, activate = change, background = Color.White.copy(alpha = .16f)) {
                                Text(CHANGE_SERVER, color = it, fontSize = (26 * scale).sp,
                                    lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                error?.let { TvFailureMessage(it, scale, Modifier.padding(24.dp * scale)) }
            }
        }
    }
}

@Composable
private fun ProfileStrip(count: Int, selected: Int, scale: Float, content: @Composable RowScope.() -> Unit) {
    val spacing = 56.dp * scale
    if (count <= CenteredProfileLimit) {
        Row(Modifier.heightIn(min = 254.dp * scale), horizontalArrangement = Arrangement.spacedBy(spacing), content = content)
        return
    }
    val density = LocalDensity.current
    val viewport = 1440.dp * scale
    val inset = 40.dp * scale
    val offset = with(density) {
        val tile = (200.dp * scale).roundToPx()
        val step = tile + spacing.roundToPx()
        val centre = inset.roundToPx() + selected * step + tile / 2
        val end = inset.roundToPx() * 2 + count * step - spacing.roundToPx() - viewport.roundToPx()
        (centre - viewport.roundToPx() / 2).coerceIn(0, end.coerceAtLeast(0))
    }
    val scroll = remember(count) { ScrollState(offset) }
    val motion = motionSpec<Float>(tween(180, easing = LinearOutSlowInEasing))
    LaunchedEffect(scroll, offset) { if (scroll.value != offset) scroll.animateScrollTo(offset, motion) }
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.width(viewport).align(Alignment.TopCenter)) {
            TvFocusScroll(horizontal = true, sectionControlled = true) {
                Row(Modifier.horizontalScroll(scroll).padding(horizontal = inset),
                    horizontalArrangement = Arrangement.spacedBy(spacing), content = content)
            }
            if (scroll.canScrollBackward) ProfileEdge(true, scale)
            if (scroll.canScrollForward) ProfileEdge(false, scale)
        }
    }
}

@Composable
private fun BoxScope.ProfileEdge(previous: Boolean, scale: Float) {
    val left = previous == (LocalLayoutDirection.current == LayoutDirection.Ltr)
    val colors = listOf(Palette.background, Palette.background.copy(alpha = 0f))
    val edge = if (previous) Alignment.TopStart else Alignment.TopEnd
    Box(Modifier.matchParentSize()) {
        Box(Modifier.align(edge).width(120.dp * scale).fillMaxHeight()
            .background(Brush.horizontalGradient(if (left) colors else colors.reversed())))
    }
    Box(Modifier.align(edge).offset(x = (if (previous) -88 else 88).dp * scale, y = 72.dp * scale)
        .size(56.dp * scale).background(Color.White.copy(alpha = .14f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(if (left) Lucide.ChevronLeft else Lucide.ChevronRight, null, Modifier.size(28.dp * scale), tint = Palette.text)
    }
}

@Composable
private fun ProfilePosition(count: Int, selected: Int, scale: Float) {
    Row(Modifier.padding(top = 18.dp * scale).heightIn(min = 32.dp * scale), verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            repeat(count) { index ->
                val current = index == selected
                Box(Modifier.size((if (current) 24 else 8).dp * scale, 8.dp * scale)
                    .background(if (current) Palette.text else Color.White.copy(alpha = .28f), CircleShape))
            }
        }
        Spacer(Modifier.width(24.dp * scale))
        Text("${selected + 1} / $count", color = Palette.secondary, fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp)
    }
}

@Composable
private fun AddTvProfile(modifier: Modifier, scale: Float, cardSize: Dp, enabled: Boolean, add: () -> Unit) {
    TvProfileItem("Add a profile", false, cardSize, scale, modifier, enabled, add) {
        val shape = RoundedCornerShape(28.dp * scale)
        Box(Modifier.size(cardSize).clip(shape).background(Color.White.copy(alpha = .08f), shape)
            .dashedOutline(Color.White.copy(alpha = if (enabled) .22f else .10f), 2.dp * scale, 28.dp * scale),
            contentAlignment = Alignment.Center) {
            Icon(Lucide.Plus, null, Modifier.size(64.dp * scale), tint = if (enabled) Palette.secondary else Palette.tertiary)
        }
    }
}
