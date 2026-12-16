package org.viptv.app.features.home

import org.viptv.app.components.TitleLogo
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.ArtFailure
import org.viptv.app.components.tvHold
import org.viptv.app.components.LiveBadge
import org.viptv.app.components.LocalListRemoval
import org.viptv.app.components.LocalNextEpisodes
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.retryAfterFailure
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
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.LocalShowRatings
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.NextEpisode
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.connection.seasonNumber

@Composable
internal fun TvCatalogCard(card: Card, scale: Float, portrait: Boolean, modifier: Modifier = Modifier,
    focused: (Card) -> Unit, open: (Card) -> Unit, showFocus: Boolean = true, focusedCaptions: Boolean = false,
    onUp: (() -> Unit)? = null, artworkWidth: androidx.compose.ui.unit.Dp? = null,
    info: (Card) -> Unit = open) {
    val focus = remember { mutableStateOf(false) }
    val actions = LocalCardActions.current
    val removal = LocalListRemoval.current
    val menu = actions != null || removal != null
    val saved = actions?.isSaved?.invoke(card) == true
    var menuOpen by remember { mutableStateOf(false) }
    val shape = remember(scale) { RoundedCornerShape(10.dp * scale) }
    val nextEpisodes = LocalNextEpisodes.current
    val nextEpisode = remember(card, nextEpisodes) { if (card.isCaughtUp()) nextEpisodes[card] else null }
    val showRatings = LocalShowRatings.current
    val states = remember(card, nextEpisode, showRatings) { TvCardStates.of(card, nextEpisode, showRatings) }
    val description = remember(card, states) { cardDescription(card, states) }
    Column(modifier.width(artworkWidth ?: (if (portrait) 232 else 384).dp * scale)
        .tvHold(enabled = menu, onHold = { menuOpen = true })
        // Clearing semantics also drops the focusable node's own properties, so the focus state is restated here.
        .onPreviewKeyEvent { event ->
            if (onUp != null && event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                event.key == androidx.compose.ui.input.key.Key.DirectionUp) { onUp(); true } else false
        }
        .onFocusChanged { if (focus.value != it.isFocused) { focus.value = it.isFocused; if (it.isFocused) focused(card) } }
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { open(card) }
        .clearAndSetSemantics {
            role = Role.Button
            text = AnnotatedString(description)
            contentDescription = description
            set(SemanticsProperties.Focused, focus.value)
            onClick { open(card); true }
        }) {
        // The surface fill is the no-art fallback, not just a loading colour: an AsyncImage with a null model draws no placeholder.
        Box(Modifier.fillMaxWidth().aspectRatio(if (portrait) 2f / 3 else 16f / 9).clip(shape).background(Palette.surface)) {
            val landscapeArt = if (portrait) null else card.landscapeArt()
            val still = if (portrait) card.poster?.takeIf { it.isNotBlank() } else (landscapeArt as? LandscapeArt.Still)?.url
            val posterUrl = (landscapeArt as? LandscapeArt.Poster)?.url
            // The initials fallback covers load failures too; key it on the art, so a reused slot never keeps a stale failure.
            val art = remember(card.poster, card.landscape) { ArtFailure(still ?: posterUrl) }
            val attempt = art.retryAfterFailure()
            Box(Modifier.fillMaxSize()) {
                when {
                    still != null && !art.gone -> key(attempt) { AsyncImage(still, card.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                        onSuccess = { art.ready() }, onError = { art.fail(it.result.throwable, still) }) }
                    posterUrl != null && !art.gone -> key(attempt) { PosterInLandscape(posterUrl, card.title,
                        onSuccess = { art.ready() }, onError = { art.fail(it.result.throwable, posterUrl) }) }
                }
                if (art.failed || still == null && landscapeArt !is LandscapeArt.Poster) CardNoArtFallback(card, scale, portrait, shape)
            }
            if (states.artLabel == "LIVE") LiveBadge(Modifier.align(Alignment.TopStart).padding(10.dp * scale), scale, television = true)
            else states.artLabel?.let { label ->
                Text(label, Modifier.align(Alignment.TopStart).padding(10.dp * scale)
                    .background(states.artLabelFill, RoundedCornerShape(6.dp * scale))
                    .padding(horizontal = 10.dp * scale, vertical = 4.dp * scale),
                    color = states.artLabelInk,
                    fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (states.watched) WatchedBadge(34.dp * scale, Modifier.align(Alignment.TopEnd), description = null)
            card.resumableFraction()?.let {
                TvWatchProgress(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start = 3.dp * scale, end = 3.dp * scale, bottom = 3.dp * scale).height(5.dp * scale), scale)
            }
            if (!portrait && card.logo != null) TitleLogo(card.logo, card.title,
                Modifier.align(Alignment.BottomStart).padding(18.dp * scale).fillMaxWidth(.62f).height(56.dp * scale),
                contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart, logoModifier = Modifier.fillMaxSize(),
                priority = org.viptv.app.images.ImagePriority.Visible) {
                Text(card.title, fontSize = (22 * scale).sp, lineHeight = (26 * scale).sp, color = Palette.text,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            CardFocusRing(focus, showFocus, scale, Modifier.matchParentSize())
            if (!portrait && !card.isPlayPending()) CardPlayBadge(focus, showFocus, scale, Modifier.align(Alignment.Center))
            if (card.isPlayPending()) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    PendingActionSpinner(Modifier.size(64.dp * scale), size = 64.dp * scale, strokeWidth = 5.dp * scale)
                }
            }
        }
        // The caption box holds one meta line; a third clips into the row below.
        if (!portrait || focusedCaptions) Box(Modifier.fillMaxWidth().heightIn(min = 76.dp * scale)) {
            CardCaptions(card, states, focus, portrait, focusedCaptions, scale)
        }
        MutationFailure(saveTarget(card), Modifier.fillMaxWidth().padding(top = 10.dp * scale), scale = scale * 1.7f, retry = false)
        if (menu && menuOpen) {
            Popup(onDismissRequest = { menuOpen = false }, popupPositionProvider = remember { TvCardMenuPosition() }, properties = PopupProperties(focusable = true)) {
                CardMenu(card, saved, removal, actions,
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
                    ?: card.identity.episode?.let { episode ->
                        "S${episode.seasonNumber()} E${episode.episode}"
                    }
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
private fun CardNoArtFallback(card: Card, scale: Float, portrait: Boolean, shape: RoundedCornerShape) {
    Box(Modifier.fillMaxSize().background(Color(0xFF1A1A1C), shape)) {
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp * scale),
            verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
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
}

@Composable
private fun CardFocusRing(focus: State<Boolean>, showFocus: Boolean, scale: Float, modifier: Modifier) {
    org.viptv.app.components.FocusOutline(focus.value && showFocus, 10.dp * scale, 3.dp * scale, modifier)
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
private fun CardCaptions(card: Card, states: TvCardStates, focus: State<Boolean>, portrait: Boolean, focusedCaptions: Boolean, scale: Float) {
    // Keep the caption text composed and skip its draw while hidden, so focus changes never re-lay-out text.
    val focused = focus.value
    Column(Modifier.drawWithContent { if (!portrait || focus.value) drawContent() }
        .padding(top = 14.dp * scale), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
        if (portrait || card.logo == null) {
            Text(card.title, Modifier.fillMaxWidth().allowsTruncation("media title under fixed-width TV card"),
                fontSize = (24 * scale).sp, lineHeight = (29 * scale).sp, color = if (portrait || focused) Palette.text else Palette.body,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            states.metaText?.let {
                Text(it, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
                    color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            states.metaLabel?.let {
                Text(it, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
                    color = Palette.secondary, maxLines = 1)
            }
            states.certification?.let { TvMediaBadge(it, scale) }
        }
    }
}
