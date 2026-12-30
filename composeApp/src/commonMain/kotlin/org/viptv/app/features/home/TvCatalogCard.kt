package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.CardPicture
import org.viptv.app.components.InputPopup
import org.viptv.app.components.LogoOrName
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.caption
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.rememberCardLogo
import org.viptv.app.components.rememberPictureChoice
import androidx.compose.foundation.Image
import org.viptv.app.components.tvHold
import org.viptv.app.components.LiveBadge
import org.viptv.app.components.LocalListRemoval
import org.viptv.app.components.LocalNextEpisodes
import org.viptv.app.components.TvMediaBadge
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.components.caughtUpNextCaption
import org.viptv.app.components.WatchedBadge
import org.viptv.app.components.isCaughtUp
import org.viptv.app.components.isCapabilityBadge
import org.viptv.app.components.isNewEpisodesBadge
import org.viptv.app.components.newEpisodesBadge
import org.viptv.app.components.newEpisodesDescription
import org.viptv.app.components.metadataParts
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.isFinished
import org.viptv.app.state.resumableFraction
import org.viptv.app.theme.LocalShowRatings
import org.viptv.app.theme.Palette
import androidx.compose.ui.graphics.graphicsLayer
import org.viptv.app.components.focusLift
import org.viptv.app.components.drawFocusOutline
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.Motion
import org.viptv.app.components.MarqueeWaitMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.viptv.app.components.LocalMarqueeWait
import kotlinx.coroutines.launch
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.NextEpisode
import org.viptv.app.components.TvCardName
import org.viptv.app.components.readsInFull
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.PENDING_PLAYBACK_LABEL
import org.viptv.app.components.isPlayPending

@Composable
internal fun TvCatalogCard(card: Card, scale: Float, portrait: Boolean, modifier: Modifier = Modifier,
    focused: (Card) -> Unit, open: (Card) -> Unit, showFocus: Boolean = true,
    onUp: (() -> Unit)? = null, artworkWidth: androidx.compose.ui.unit.Dp? = null,
    info: (Card) -> Unit = open, logoAlpha: () -> Float = { 1f }) {
    val focus = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val wait = LocalMarqueeWait.current
    val look = remember(scope, wait) { CardLook(scope, wait) }
    val reduced = LocalReducedMotion.current
    val actions = LocalCardActions.current
    val pending = card.isPlayPending()
    val removal = LocalListRemoval.current
    val menu = actions != null || removal != null
    var menuOpen by remember { mutableStateOf(false) }
    val shape = remember(scale) { RoundedCornerShape(10.dp * scale) }
    val nextEpisodes = LocalNextEpisodes.current
    val nextEpisode = remember(card, nextEpisodes) { if (card.isCaughtUp()) nextEpisodes[card] else null }
    val showRatings = LocalShowRatings.current
    val states = remember(card, nextEpisode, showRatings) { TvCardStates.of(card, nextEpisode, showRatings) }
    val description = remember(card, states) { cardDescription(card, states) }
    val logo = rememberCardLogo(card.logo.takeUnless { portrait })
    val pictureFrame = if (portrait) PictureFrame.Poster else PictureFrame.Wide
    val picture = rememberPictureChoice(card, pictureFrame)
    Column(modifier.width(artworkWidth ?: (if (portrait) 232 else 384).dp * scale)
        .tvHold(enabled = menu, onHold = { menuOpen = true })
        // Clearing semantics also drops the focusable node's own properties, so the focus state is restated here.
        .onPreviewKeyEvent { event ->
            if (onUp != null && event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                event.key == androidx.compose.ui.input.key.Key.DirectionUp) { onUp(); true } else false
        }
        .onFocusLook { look.update(it, reduced) }
        .onFocusChanged { if (focus.value != it.isFocused) { focus.value = it.isFocused; if (it.isFocused) focused(card) } }
        .pointerClickable(interactionSource = null, indication = null) { open(card) }
        .clearAndSetSemantics {
            role = Role.Button
            text = AnnotatedString(description)
            contentDescription = description
            set(SemanticsProperties.Focused, focus.value)
            if (pending) stateDescription = PENDING_PLAYBACK_LABEL
            onClick { open(card); true }
        }) {
        // The surface fill is the no-art fallback, not just a loading colour: an AsyncImage with a null model draws no placeholder.
        Box(Modifier.fillMaxWidth().aspectRatio(if (portrait) 2f / 3 else 16f / 9)
            .then(if (showFocus) Modifier.focusLift(look, 12.dp * scale) else Modifier).clip(shape)
            .drawWithContent {
                drawContent()
                if (showFocus && !pending) drawFocusOutline(look.opacity, 10.dp * scale, 3.dp * scale)
            }.background(Palette.surface)) {
            val logoPlace = Modifier.align(Alignment.BottomStart).padding(18.dp * scale).fillMaxWidth(.62f).height(56.dp * scale)
            CardPicture(card, card.title, frame = pictureFrame, choice = picture) {
                Box(Modifier.fillMaxSize().background(Color(0xFF1A1A1C), shape)) {
                    LogoOrName(logo, card.title, logoPlace, Alignment.BottomStart) {
                        CardPlateName(card, scale, portrait, Modifier.align(Alignment.BottomStart))
                    }
                }
            }
            if (states.artLabel == "LIVE") LiveBadge(Modifier.align(Alignment.TopStart).padding(10.dp * scale), scale, television = true)
            else states.artLabel?.let { label ->
                Text(label, Modifier.align(Alignment.TopStart).padding(10.dp * scale)
                    .background(states.artLabelFill, RoundedCornerShape(6.dp * scale))
                    .padding(horizontal = 10.dp * scale, vertical = 4.dp * scale),
                    color = states.artLabelInk,
                    fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (states.watched) WatchedBadge(34.dp * scale, Modifier.align(Alignment.TopEnd), description = null)
            card.resumableFraction()?.let {
                TvWatchProgress(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start = 3.dp * scale, end = 3.dp * scale, bottom = 3.dp * scale).height(5.dp * scale), scale)
            }
            if (!picture.missing) logo.painter?.let { Image(it, card.title, logoPlace.graphicsLayer { alpha = logoAlpha() },
                contentScale = ContentScale.Fit, alignment = Alignment.BottomStart) }
            if (showFocus && pending) androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                drawFocusOutline(look.opacity, 10.dp * scale, 3.dp * scale)
            }
            if (!portrait && !pending) CardPlayBadge(look, showFocus, scale, Modifier.align(Alignment.Center))
            if (pending) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    PendingActionSpinner(Modifier.size(64.dp * scale), size = 64.dp * scale, strokeWidth = 5.dp * scale)
                }
            }
        }
        CardCaptions(card, states, look, scale)
        if (menu && menuOpen) {
            InputPopup(onDismissRequest = { menuOpen = false }, popupPositionProvider = remember { TvCardMenuPosition() }) {
                CardMenu(card, actions?.isSaved?.invoke(card) == true, removal, actions,
                    onDismiss = { menuOpen = false },
                    onPlay = { menuOpen = false; (actions?.play ?: open).invoke(card) },
                    onInfo = { menuOpen = false; info(card) },
                    onToggleSave = actions?.let { { menuOpen = false; it.toggleSave(card) } },
                    scale = scale, television = true)
            }
        }
    }
}

private data class TvCardStates(
    val artLabel: String?,
    val artLabelFill: Color,
    val artLabelInk: Color,
    val watched: Boolean,
    val metaLabel: String?,
    val certification: String?,
    val metaText: String?,
) {
    companion object {
        fun of(card: Card, nextEpisode: NextEpisode?, includeRating: Boolean): TvCardStates {
            val badges = card.badges.filter { !it.equals("Simkl", true) }
            val lower = badges.map { it.lowercase() }
            val watched = card.isFinished()
            val live = card.identity.kind.equals("channel", true) || card.identity.kind.equals("tv", true) ||
                "live" in lower
            val newEpisode = card.newEpisodesBadge()
            val ended = badges.firstOrNull { it.equals("Ended", true) }
            val returning = badges.firstOrNull { it.equals("Returning", true) }
            val other = badges.firstOrNull { badge ->
                !isCapabilityBadge(badge) && !isNewEpisodesBadge(badge) && !badge.equals("New episode", true) && !badge.equals("Ended", true) &&
                    !badge.equals("Watched", true) && !badge.equals("Returning", true)
            }
            val label = when {
                live && badges.any { it.equals("LIVE", true) } -> "LIVE"
                newEpisode != null -> newEpisode
                ended != null -> "Ended"
                else -> other
            }
            val loud = label != null && isNewEpisodesBadge(label)
            val fill = when {
                loud -> Palette.text
                else -> Color(0xFF0B0B0C).copy(alpha = .8f)
            }
            val ink = when {
                loud -> Palette.background
                else -> Palette.text
            }
            return TvCardStates(
                artLabel = label,
                artLabelFill = fill,
                artLabelInk = ink,
                watched = watched,
                metaLabel = (returning ?: other)?.takeIf { it != label } ?: nextEpisode?.caughtUpNextCaption(),
                certification = card.metadata?.certification?.takeIf { it.isNotBlank() },
                metaText = card.subtitle?.takeIf { it.isNotBlank() }
                    ?: card.identity.episode?.caption()
                    ?: card.metadataParts(includeRating).take(3).takeIf { it.isNotEmpty() }?.joinToString(" · "),
            )
        }
    }
}

private fun cardDescription(card: Card, states: TvCardStates): String = buildString {
    append(card.title)
    states.metaText?.let { append(", ").append(it) }
    states.artLabel?.let { append(", ").append(newEpisodesDescription(it)) }
    if (states.watched) append(", ").append(WATCHED_BADGE)
    states.metaLabel?.let { append(", ").append(it) }
    states.certification?.let { append(", rated ").append(it) }
    card.resumableFraction()?.let { append(", ").append(((it.toFloat().coerceIn(0f, 1f)) * 100).toInt()).append("% watched") }
}

@Composable
private fun CardPlateName(card: Card, scale: Float, portrait: Boolean, modifier: Modifier) {
    Column(modifier.padding(14.dp * scale), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
        Text(
            card.title,
            color = Palette.text.copy(alpha = .9f),
            fontSize = ((if (portrait) 26 else 22) * scale).sp,
            lineHeight = ((if (portrait) 32 else 28) * scale).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        card.metadata?.year?.let {
            Text("$it", color = Palette.secondary, fontSize = (18 * scale).sp, fontWeight = FontWeight.Medium)
        }
    }
}

// Moving the D-pad updates paint and placement immediately. Only the one
// title that stays focused long enough needs its text layout to change.
@Stable
private class CardLook(private val scope: CoroutineScope, private val wait: suspend (Long) -> Unit) : State<Boolean> {
    override var value by mutableStateOf(false)
        private set
    var opacity by mutableFloatStateOf(0f)
        private set
    val marquee = mutableStateOf(false)
    private var fade: Job? = null
    private var dwell: Job? = null

    fun update(focused: Boolean, reduced: Boolean) {
        if (value == focused) return
        value = focused
        fade?.cancel()
        dwell?.cancel()
        val target = if (focused) 1f else 0f
        if (reduced) {
            opacity = target
            marquee.value = false
            return
        }
        if (opacity != target) fade = scope.launch {
            animate(opacity, target, animationSpec = tween(Motion.response, easing = Motion.standard)) { level, _ ->
                opacity = level
            }
            // The outgoing label is still highlighted during the fade. Let
            // it finish before restoring ellipsis and remeasuring the text.
            if (!focused) marquee.value = false
        } else if (!focused) marquee.value = false
        if (focused && !marquee.value) dwell = scope.launch {
            wait(MarqueeWaitMillis)
            marquee.value = true
        }
    }
}

@Composable
private fun CardPlayBadge(focus: State<Boolean>, showFocus: Boolean, scale: Float, modifier: Modifier) {
    // The badge stays composed and is gated in the draw phase: toggling it on focus re-lays-out the whole shelf.
    Box(modifier.size(72.dp * scale).drawWithContent { if (focus.value && showFocus) drawContent() }
        .background(Color.White.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(30.dp * scale))
    }
}

@Composable
private fun CardCaptions(card: Card, states: TvCardStates, focus: CardLook, scale: Float) {
    val hasMeta = states.metaText != null || states.metaLabel != null || states.certification != null
    TvCardName(card.title, focus, scale, marquee = focus.marquee, meta = if (!hasMeta) null else ({
        Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            states.metaText?.let {
                Text(it, Modifier.weight(1f, fill = false).readsInFull(focus.marquee), fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
                    color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            states.metaLabel?.let {
                Text(it, Modifier.readsInFull(focus.marquee), fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
                    color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        states.certification?.let { TvMediaBadge(it, scale) }
    }))
}
