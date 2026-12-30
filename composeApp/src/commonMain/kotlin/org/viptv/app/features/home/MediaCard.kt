package org.viptv.app.features.home

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupPositionProvider
import com.composables.icons.lucide.Ellipsis
import com.composables.icons.lucide.Lucide
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.ArtWatchedBadge
import org.viptv.app.components.CardPicture
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.InputPopup
import org.viptv.app.components.readsInFull
import org.viptv.app.components.ClampedText
import org.viptv.app.components.HoverFill
import org.viptv.app.components.pressScale
import org.viptv.app.components.responseSpec
import org.viptv.app.components.WatchedBadge
import org.viptv.app.components.cardChip
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.features.details.remainingMinutesLabel
import org.viptv.app.components.caughtUpCaption
import org.viptv.app.components.caughtUpNextCaption
import org.viptv.app.components.LocalNextEpisodes
import org.viptv.app.components.Motion
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.state.isFinished
import org.viptv.app.state.resumableFraction
import org.viptv.app.state.MutationTarget
import org.viptv.app.components.LocalListRemoval
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.components.LocalCardOverflow
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.LocalKeyboardFocusVisible
import org.viptv.app.components.newEpisodesDescription
import org.viptv.app.components.tvHold
import org.viptv.app.components.holdMenu
import org.viptv.app.components.secondaryClickMenu
import org.viptv.app.components.titleNewTabClick
import org.viptv.app.features.search.searchMatchHighlight
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.Palette
import org.viptv.app.components.focusLift
import org.viptv.engine.wire.Card
import org.viptv.app.components.pointerClickable

internal class CardActions(
    val play: (Card) -> Unit,
    val toggleSave: (Card) -> Unit,
    val isSaved: (Card) -> Boolean,
    val chooseSource: ((Card) -> Unit)? = null,
    val playFromStart: ((Card) -> Unit)? = null,
    val markWatched: ((Card) -> Unit)? = null,
    val enrichSummary: ((Card) -> Unit)? = null,
    val summary: ((Card) -> Card?)? = null,
)

internal val LocalCardActions = compositionLocalOf<CardActions?> { null }

@Composable
fun MediaCard(card: Card, width: Int = 240, portrait: Boolean = false, showLabels: Boolean = true, onFocus: (Card) -> Unit = {}, open: (Card) -> Unit, labelScale: Float = 1f, cornerRadius: androidx.compose.ui.unit.Dp = 8.dp, focusWidth: androidx.compose.ui.unit.Dp = 3.dp, showFocusOutline: Boolean = true, modifier: Modifier = Modifier,
    watchedBadgeSize: Dp? = null,
    select: ((Card) -> Unit)? = null,
    onHover: ((Boolean) -> Unit)? = null,
    scale: Float = 1f,
    searchQuery: String? = null,
    progressCard: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    val accent = Palette.accent
    val remaining = if (progressCard && (card.metadata?.runtime_minutes ?: 0) > 0) remainingMinutesLabel(card) else null
    val actions = LocalCardActions.current
    val removal = LocalListRemoval.current
    val menu = actions != null || removal != null
    val nextEpisodes = LocalNextEpisodes.current
    val caughtUp = remember(card) { card.caughtUpCaption() }
    val nextCaption = remember(card, caughtUp, nextEpisodes) {
        if (caughtUp != null) nextEpisodes[card]?.caughtUpNextCaption() else null
    }
    val desktop = LocalPointerHover.current
    val television = !desktop && !LocalCardOverflow.current
    val gapScale = if (television) scale else 1f
    val press = remember { MutableInteractionSource() }
    // The clickable already reports hover. Touch and remote cards never need a pointer overlay.
    val hovered = if (desktop || onHover != null) press.collectIsHoveredAsState() else null
    if (onHover != null && hovered != null) {
        val over = hovered.value
        LaunchedEffect(over) { onHover(over) }
    }
    val keyboard = LocalKeyboardFocusVisible.current
    val focusVisible = focused && keyboard.drawn
    var menuAt by remember { mutableStateOf<IntOffset?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf<MutationTarget?>(null) }
    val activate = select ?: actions?.play ?: open
    val reveal = if (pressed != null) Modifier.bringIntoViewRequester(rememberFailureReveal(pressed)) else Modifier
    val hold = if (television && menu) Modifier.tvHold(onHold = { menuOpen = true }) else Modifier
    Column(modifier.then(reveal).width(width.dp)
        .secondaryClickMenu(desktop || removal != null) { menuAt = it; menuOpen = true }
        .then(hold)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus(card) }
        .titleNewTabClick(card)
        .pointerClickable(interactionSource = press, indication = null) { (select ?: open)(card) }
        .holdMenu(LocalCardOverflow.current && menu) { menuAt = it; menuOpen = true }) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (portrait) 2f / 3 else 16f / 9).pressScale(press, Motion.card)
            .focusLift(focusVisible && showFocusOutline, cornerRadius)
            .clip(RoundedCornerShape(cornerRadius)).background(Palette.raised)) {
            if (width > 0) {
                val density = LocalDensity.current
                CardArtwork(card, portrait, with(density) { width.dp.toPx().toInt() },
                    with(density) { (width * (if (portrait) 1.5f else 0.5625f)).dp.toPx().toInt() }, labelScale.coerceAtLeast(1f))
            } else BoxWithConstraints(Modifier.matchParentSize()) {
                CardArtwork(card, portrait, constraints.maxWidth, constraints.maxHeight, labelScale.coerceAtLeast(1f))
            }
            card.cardChip()?.let { chip -> Surface(Modifier.align(Alignment.TopStart).padding(8.dp).widthIn(max = (width - 16).coerceAtLeast(0).dp), shape = RoundedCornerShape(4.dp), color = Palette.text) {
                val spoken = newEpisodesDescription(chip)
                ClampedText(chip, Modifier.padding(horizontal = 6.dp, vertical = 3.dp).semantics { contentDescription = spoken }, color = Palette.background, fontSize = (10 * labelScale.coerceAtLeast(1f)).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            } }
            if (card.isFinished()) {
                if (watchedBadgeSize != null) WatchedBadge(watchedBadgeSize, Modifier.align(Alignment.TopEnd))
                else ArtWatchedBadge(Modifier.matchParentSize())
            }
            if (desktop && hovered != null) CardHover(hovered, Modifier.matchParentSize(), content = { CardHoverPlay(it) })
            if (remaining != null) {
                Text(remaining, Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 11.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = .78f))
                    .padding(horizontal = 7.dp, vertical = 3.dp), color = Color.White,
                    fontSize = (if (width < 220) 11 else 12).sp, fontWeight = FontWeight.SemiBold)
            }
            if (LocalCardOverflow.current && menu && !(progressCard && showLabels)) {
                var at by remember { mutableStateOf(IntOffset.Zero) }
                val more = remember { MutableInteractionSource() }
                Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)
                    .onPlaced {
                        val offset = it.positionInParent()
                        at = IntOffset(offset.x.roundToInt(), offset.y.roundToInt())
                    }
                    .size(44.dp).pressScale(more, Motion.button).background(HoverFill.cardScrim, CircleShape)
                    .pointerClickable(interactionSource = more, indication = null, role = Role.Button,
                        onClickLabel = "More actions") { menuAt = at; menuOpen = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Lucide.Ellipsis, "More actions", Modifier.size(20.dp), tint = Palette.text)
                }
            }
            card.resumableFraction()?.let { progress ->
                val p = progress.toFloat().coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(4.dp).drawBehind {
                    val bar = size.height
                    drawRoundRect(Palette.raised.copy(alpha = 0.9f), cornerRadius = CornerRadius(bar / 2), size = Size(size.width, bar))
                    if (p > 0f) drawRoundRect(accent, cornerRadius = CornerRadius(bar / 2), size = Size(size.width * p, bar))
                })
            }
            if (card.isPlayPending()) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    PendingActionSpinner(size = 40.dp, strokeWidth = 3.dp)
                }
            }
            // A focused card draws only its focus outline, never the hover ring as well.
            if (desktop && hovered != null) CardHover(hovered, Modifier.matchParentSize(), hidden = focusVisible && showFocusOutline) {
                CardHoverRing(cornerRadius, it)
            }
            if (showFocusOutline) {
                // Touch scrolling does not need a focus animation on every poster.
                // Retain the outline after its first keyboard focus for fade-out.
                val keyboardUsed = remember { mutableStateOf(false) }
                if (focusVisible && !keyboardUsed.value) SideEffect { keyboardUsed.value = true }
                if (desktop || television || focusVisible || keyboardUsed.value)
                    org.viptv.app.components.FocusOutline(focused, cornerRadius, focusWidth, Modifier.matchParentSize())
            }
        }
        if (showLabels) {
            Spacer(Modifier.height(9.dp * gapScale))
            val captions = @Composable {
                val weight = if (progressCard) FontWeight.SemiBold else FontWeight.Medium
                if (searchQuery.isNullOrBlank()) {
                    Text(card.title, Modifier.fillMaxWidth().readsInFull(focused), fontSize = (14 * labelScale).sp, lineHeight = (18 * labelScale).sp,
                        fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    val highlighted = remember(card.title, searchQuery) { searchMatchHighlight(card.title, searchQuery) }
                    Text(highlighted, Modifier.fillMaxWidth().readsInFull(focused), fontSize = (14 * labelScale).sp, lineHeight = (18 * labelScale).sp,
                        fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                (card.subtitle ?: caughtUp)?.let { Text(it, Modifier.readsInFull(focused), fontSize = (12 * labelScale).sp, lineHeight = (16 * labelScale).sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                nextCaption?.let { Text(it, Modifier.readsInFull(focused), fontSize = (12 * labelScale).sp, lineHeight = (16 * labelScale).sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (progressCard && menu) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) { captions() }
                    var buttonFocused by remember { mutableStateOf(false) }
                    var buttonAt by remember { mutableStateOf(IntOffset.Zero) }
                    Box(Modifier.size(44.dp).onPlaced { button ->
                        val base = button.parentLayoutCoordinates?.parentLayoutCoordinates ?: return@onPlaced
                        val offset = base.localPositionOf(button, Offset.Zero)
                        buttonAt = IntOffset(offset.x.roundToInt(), offset.y.roundToInt())
                    }.onFocusChanged { buttonFocused = it.isFocused }
                        .insetFocusOutline(buttonFocused, 22.dp)
                        .pointerClickable(role = Role.Button, onClickLabel = "More actions", shape = CircleShape) {
                            menuAt = buttonAt
                            menuOpen = true
                        }, contentAlignment = Alignment.Center) {
                        Icon(Lucide.Ellipsis, "More actions", Modifier.size(19.dp), tint = Palette.secondary)
                    }
                }
            } else captions()
        }
        if (!television) TitleFailures(card, removal, Modifier.fillMaxWidth().padding(top = 6.dp * gapScale), scale = labelScale.coerceAtLeast(1f), retry = true)
        if (menu && (menuOpen || menuAt != null)) {
            val saved = actions?.isSaved?.invoke(card) == true
            val present: @Composable () -> Unit = {
                CardMenu(card, saved, removal, actions,
                    onDismiss = { menuOpen = false },
                    onPlay = { menuOpen = false; activate(card) },
                    onInfo = { menuOpen = false; open(card) },
                    onToggleSave = actions?.let { { menuOpen = false; it.toggleSave(card) } },
                    pressed = { if (!television) pressed = it },
                    visible = menuOpen, onClosed = { menuAt = null }, scale = scale, television = television)
            }
            menuAt?.let { at ->
                InputPopup(popupPositionProvider = CardMenuPosition(at), onDismissRequest = { menuOpen = false }) {
                    present()
                }
            }
            if (menuAt == null && menuOpen) {
                InputPopup(popupPositionProvider = TvCardMenuPosition(), onDismissRequest = { menuOpen = false }) {
                    present()
                }
            }
        }

    }
}

@Composable
private fun CardArtwork(card: Card, portrait: Boolean, slotW: Int, slotH: Int, labelScale: Float) {
    CardPicture(card, card.title, frame = if (portrait) PictureFrame.Poster else PictureFrame.Wide, slotWidth = slotW, slotHeight = slotH) {
        MissingArtTile(card.title, labelScale, logo = card.logo.takeUnless { portrait })
    }
}

internal const val MEDIA_CARD_HOVER_TAG = "media-card-hover"
internal const val MEDIA_CARD_HOVER_RING_TAG = "media-card-hover-ring"

// Keep only the overlay alive through fade-out. Animation ticks update its
// layer without rebuilding the artwork, text, menus or click handlers.
@Composable
private fun CardHover(hovered: State<Boolean>, modifier: Modifier, hidden: Boolean = false, content: @Composable (Modifier) -> Unit) {
    val show = hovered.value && !hidden
    var visible by remember { mutableStateOf(false) }
    if (!show && !visible) return
    val opacity = remember { Animatable(0f) }
    val spec = responseSpec<Float>()
    LaunchedEffect(show, spec) {
        visible = true
        opacity.animateTo(if (show) 1f else 0f, spec)
        visible = show
    }
    // Leave the input frame free of overlay layout while opacity is still zero.
    if (visible) content(modifier.graphicsLayer { alpha = opacity.value })
}

@Composable
private fun CardHoverPlay(modifier: Modifier) {
    val play = painterResource(Res.drawable.ic_play_zip)
    val tint = remember { ColorFilter.tint(Palette.text) }
    Canvas(modifier.testTag(MEDIA_CARD_HOVER_TAG)) {
        drawRect(Color.Black.copy(alpha = .28f))
        val radius = 48.dp.roundToPx() / 2f
        val stroke = 1.dp.roundToPx().coerceAtLeast(1).toFloat()
        drawCircle(Color.Black.copy(alpha = .58f), radius)
        drawCircle(Color.White.copy(alpha = .32f), radius - stroke / 2f, style = Stroke(stroke))
        val icon = 18.dp.roundToPx().toFloat()
        translate((size.width - icon) / 2f, (size.height - icon) / 2f) {
            with(play) { draw(Size(icon, icon), colorFilter = tint) }
        }
    }
}

@Composable
private fun CardHoverRing(radius: Dp, modifier: Modifier) {
    Canvas(modifier.testTag(MEDIA_CARD_HOVER_RING_TAG)) {
        val stroke = 2.dp.toPx()
        drawRoundRect(Palette.text, Offset(stroke / 2, stroke / 2),
            Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f)),
            CornerRadius((radius.toPx() - stroke / 2).coerceAtLeast(0f)), style = Stroke(stroke))
    }
}

private class CardMenuPosition(private val at: IntOffset) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
        layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset = IntOffset(
        (anchorBounds.left + at.x).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
        (anchorBounds.top + at.y).coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
    )
}
