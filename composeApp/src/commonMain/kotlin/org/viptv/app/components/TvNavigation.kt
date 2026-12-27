package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.connection.Profile
import org.viptv.app.features.entry.ProfileAvatar
import org.viptv.app.state.Screen
import org.viptv.app.components.tvFocusOutline
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.app.theme.viptvDisplayFamily

internal val TvNavigationHeight = 132.dp

@Composable
internal fun TvNavigation(selected: Screen, profile: Profile?, navigate: (Screen) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = maxWidth / 1920.dp
        val width = maxWidth
        val destinations = desktopDestinations.filter { it.screen !in listOf(Screen.Discover, Screen.History) && (it.screen != Screen.Anime || LocalAnimeAvailable.current) }
        val tabFocus = LocalTvTabFocus.current
        val initial = tabFocus?.tab ?: remember { FocusRequester() }
        val onARail = destinations.any { it.screen == selected }
        val corner = LocalTvCorner.current
        Box(Modifier.fillMaxWidth().height(TvNavigationHeight * scale).background(Scrim.tvTopBar))
        // Up from the page lands on the selected rail: Compose's 2D search would pick the left-most icon instead.
        Box(Modifier.fillMaxWidth().heightIn(min = TvNavigationHeight * scale).focusProperties {
            onEnter = {
                when (requestedFocusDirection) {
                    FocusDirection.Right -> cancelFocusChange()
                    FocusDirection.Up -> if (corner?.enter() != true && onARail) initial.requestPlacedFocus()
                    else -> Unit
                }
            }
            onExit = { if (requestedFocusDirection == FocusDirection.Down) corner?.enter() }
        }.onFocusChanged { tabFocus?.headerFocused = it.hasFocus }.focusGroup()) {
        DisposableEffect(tabFocus) { onDispose { tabFocus?.headerFocused = false } }
        LaunchedEffect(selected) {
            val restoring = tabFocus?.restoring?.also { tabFocus.restoring = null }
            if (selected in listOf(Screen.Movies, Screen.Series, Screen.Anime, Screen.Live, Screen.Calendar, Screen.Library, Screen.History) &&
                restoring?.await() != true) initial.requestPlacedFocus()
            tabFocus?.settle()
        }
        var menu by remember { mutableStateOf(false) }
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val tabStyle = LocalTextStyle.current.copy(fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
        val brandStyle = LocalTextStyle.current.copy(fontSize = (32 * scale).sp, lineHeight = (32 * scale).sp,
            fontWeight = FontWeight.ExtraBold, fontFamily = viptvDisplayFamily(), letterSpacing = (-1.28f * scale).sp)
        val tabPadding = 36.dp * scale
        val rowGap = 8.dp * scale
        fun labelWidth(label: String) = with(density) { textMeasurer.measure(label, style = tabStyle, maxLines = 1, softWrap = false).size.width.toDp() }
        val glyph = with(density) { (TvBarGlyph * scale).sp.toDp() }
        val rowWidth = destinations.fold(tabPadding + glyph + TvBarLeadingGap * scale + labelWidth("Search") + rowGap * destinations.size.toFloat()) { total, destination ->
            total + labelWidth(destination.label) + tabPadding
        }
        val profileLabel = profile?.name ?: "Profile"
        val profileWidth = tabPadding + (if (profile != null) TvBarAvatar * scale else glyph) + TvBarLeadingGap * scale + minOf(labelWidth(profileLabel), TvBarNameMax * scale)
        val brandWidth = 56.dp * scale + with(density) {
            textMeasurer.measure("VIPTV", style = brandStyle, maxLines = 1, softWrap = false).size.width.toDp()
        }
        val profileLeft = width - 96.dp * scale - profileWidth
        val rowEnd = profileLeft - 16.dp * scale
        val defaultRowStart = 300.dp * scale
        val brandStart = 96.dp * scale
        val showBrand = brandStart + brandWidth + 16.dp * scale <= defaultRowStart && defaultRowStart + rowWidth <= rowEnd
        val rowStart = if (showBrand) defaultRowStart else brandStart
        val rowAvailable = (rowEnd - rowStart).coerceAtLeast(0.dp)
        if (showBrand) Box(Modifier.offset(brandStart, 44.dp * scale)) {
            Brand(44.dp * scale, (32 * scale).sp, 12.dp * scale, (-1.28f * scale).sp, (32 * scale).sp)
        }
        // One focus target per item, chained left/right: Compose's 2D search would otherwise drop from the nav into a card below.
        val navFocus = remember(destinations.size) { List(destinations.size + 1) { androidx.compose.ui.focus.FocusRequester() } }
        // The outage banner sits above the rail and never takes focus; Up is how the D-pad reaches its Retry.
        val banner = LocalTvBannerFocus.current
        val topStop = banner?.requester ?: androidx.compose.ui.focus.FocusRequester.Cancel
        var bannerHadFocus by remember { mutableStateOf(false) }
        LaunchedEffect(banner) {
            if (banner == null) {
                if (bannerHadFocus) { initial.requestPlacedFocus(); bannerHadFocus = false }
            } else snapshotFlow { banner.focused.value }.collect { bannerHadFocus = it }
        }
        val profileFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        val firstAction = remember { androidx.compose.ui.focus.FocusRequester() }
        val scrolls = rowWidth > rowAvailable
        val scrollState = rememberScrollState()
        val ringRoom = tvRingReach(scale)
        val fade = if (scrolls) TvBarEdgeFade * scale else 0.dp
        // The fade's offscreen layer clips to its bounds, so the ring's vertical reach is padded inside it.
        val rowPlacement = if (scrolls) Modifier.offset(rowStart - ringRoom, 38.dp * scale - ringRoom)
            .widthIn(max = rowAvailable + ringRoom * 2f).edgeFade(scrollState, fade).horizontalScroll(scrollState)
            .padding(horizontal = ringRoom, vertical = ringRoom)
        else Modifier.offset(rowStart, 38.dp * scale)
        TvFocusScroll(horizontal = true) { Row(rowPlacement.heightIn(min = 56.dp * scale).focusGroup(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(rowGap)) {
            TvBarItem("Search", scale, Modifier.focusRequester(navFocus[0]).focusProperties {
                left = androidx.compose.ui.focus.FocusRequester.Cancel
                right = navFocus[1]
                up = topStop
            }, edgeRoom = fade, leading = { tint -> Icon(Lucide.Search, null, Modifier.size(glyph), tint = tint) }) { navigate(Screen.Search) }
            destinations.forEachIndexed { index, destination ->
                val current = destination.screen == selected
                TvBarItem(destination.label, scale, (if (current) Modifier.focusRequester(initial).onFocusChanged { tabFocus?.tabFocused = it.isFocused } else Modifier)
                    .focusRequester(navFocus[index + 1])
                    .focusProperties {
                        left = navFocus[index]
                        right = if (index == destinations.lastIndex) profileFocus else navFocus[index + 2]
                        up = topStop
                    }, selected = current, edgeRoom = fade) {
                    if (!current) tabFocus?.chose(destination.screen)
                    navigate(destination.screen)
                }
            }
        } }
        Box(Modifier.align(Alignment.TopEnd).padding(end = 96.dp * scale, top = 38.dp * scale)) {
            TvBarItem(profileLabel, scale, Modifier.focusRequester(profileFocus).focusProperties {
                left = navFocus[destinations.size]
                right = androidx.compose.ui.focus.FocusRequester.Cancel
                up = topStop
            }, description = "Profile menu", labelMax = TvBarNameMax * scale, leading = { tint ->
                if (profile != null) ProfileAvatar(profile, TvBarAvatar * scale, TvBarAvatar * scale / 2)
                else Icon(Lucide.UserRound, null, Modifier.size(glyph), tint = tint)
            }) { menu = true }
            val close = { menu = false; runCatching { profileFocus.requestFocus() } }
            PopoverMenu(menu, { close() }, paneTitle = "Profile menu", scale = scale, television = true) {
                profileMenuActions.forEachIndexed { index, action ->
                    PopoverMenuItem(action.label, action.icon, requester = firstAction.takeIf { index == 0 }) { close(); navigate(action.destination) }
                }
            }
        }
        }
    }
}

private const val TvBarGlyph = 30f
private val TvBarLeadingGap = 10.dp
private val TvBarAvatar = 48.dp
private val TvBarEdgeFade = 96.dp

private fun Modifier.edgeFade(state: ScrollState, width: Dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val w = width.toPx()
        val start = (state.value / w).coerceIn(0f, 1f)
        val end = ((state.maxValue - state.value) / w).coerceIn(0f, 1f)
        if (start > 0f) drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 1f - start), 1f to Color.Black, startX = 0f, endX = w),
            size = Size(w, size.height), blendMode = BlendMode.DstIn)
        if (end > 0f) drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Black.copy(alpha = 1f - end), startX = size.width - w, endX = size.width),
            topLeft = Offset(size.width - w, 0f), size = Size(w, size.height), blendMode = BlendMode.DstIn)
    }
private val TvBarNameMax = 240.dp
private val TvBarLinePadding = 8.dp

@Composable
private fun TvBarItem(label: String, scale: Float, modifier: Modifier, selected: Boolean = false, description: String? = null,
    labelMax: Dp = Dp.Unspecified, edgeRoom: Dp = 0.dp, leading: (@Composable (Color) -> Unit)? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp * scale)
    val color = if (selected || focused) Palette.text else Palette.body
    val inView = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val ring = with(LocalDensity.current) { tvRingReach(scale).toPx() }
    val room = with(LocalDensity.current) { ring + edgeRoom.toPx() }
    LaunchedEffect(focused, size) {
        if (focused && size != IntSize.Zero) inView.bringIntoView(Rect(-room, -ring, size.width + room, size.height + ring))
    }
    Box(modifier.then(if (selected) Modifier.width(IntrinsicSize.Max) else Modifier).heightIn(min = 56.dp * scale)
        .bringIntoViewRequester(inView).onSizeChanged { size = it }
        .onFocusLook { focused = it }
        .background(if (focused) Palette.raised else Color.Transparent, shape)
        .tvFocusOutline(focused, 8.dp * scale, scale, width = 3.dp)
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
            role = if (description != null) Role.Button else null, shape = shape, onClick = onClick)
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
        .padding(horizontal = 18.dp * scale), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvBarLeadingGap * scale)) {
            leading?.invoke(color)
            val line = Modifier.padding(vertical = TvBarLinePadding * scale)
            if (labelMax.isSpecified) Text(label, line.widthIn(max = labelMax).readsInFull(focused), color = color,
                fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Medium,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            else Text(label, line, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, color = color,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
        }
        if (selected) Box(Modifier.align(Alignment.BottomCenter).offset(y = (-4).dp * scale)
            .fillMaxWidth().height(3.dp * scale).background(Palette.text, RoundedCornerShape(2.dp * scale)))
    }
}
