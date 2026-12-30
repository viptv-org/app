package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.favouriteStarPainter
import org.jetbrains.compose.resources.stringResource
import org.viptv.app.components.LocalTvHoldRelease
import org.viptv.app.components.TvOkKeys
import org.viptv.app.components.isCancelledOrRepeatedTvPress
import org.viptv.app.components.tvPressStart
import org.viptv.app.resources.Res
import org.viptv.app.resources.favourite_saving_off
import org.viptv.app.resources.favourite_saving_on
import org.viptv.app.features.live.favouriteActionLabel
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.playbackEndTime
import org.viptv.app.player.subtitleObstacle
import org.viptv.app.theme.Palette
import org.viptv.app.components.LiveBadge
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.components.readsInFull
import org.viptv.engine.wire.Card

@Composable
internal fun BoxScope.TvPlayerControls(state: TvPlayerState, title: Card?, extras: TvPlaybackExtras, scale: Float,
    timeline: FocusRequester, audio: FocusRequester, source: FocusRequester, paused: Boolean, toggle: () -> Unit, previewCommand: ((PlayerCommand) -> Unit)?,
    chooseSources: (() -> Unit)?, playEpisode: ((Card) -> Unit)?) {
    val live = state.live
    val favourite = extras.liveFavourite.takeIf { live && state.visible }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .72f),
        (280f / 1080f) to Color.Transparent, (640f / 1080f) to Color.Transparent, 1f to Color.Black.copy(alpha = .82f))))
    Column(Modifier.align(Alignment.TopStart).padding(start = 96.dp * scale, end = (if (live) 96 else 400).dp * scale, top = 64.dp * scale), verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp * scale)) {
            if (live) LiveBadge(scale = scale, television = true)
            Text(title?.title ?: "Playback", fontSize = (30 * scale).sp, lineHeight = (38 * scale).sp, fontWeight = FontWeight.Bold)
        }
        val subtitle = if (live) title?.subtitle?.takeIf { it.isNotBlank() } ?: "Live TV" else title?.subtitle
        subtitle?.let { Text(it, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary) }
    }
    if (!live) (extras.endTime ?: state.duration?.let { playbackEndTime((it - state.position).coerceAtLeast(0)) })?.let { Text("Ends at $it", Modifier.align(Alignment.TopEnd).padding(end = 96.dp * scale, top = 72.dp * scale),
        fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary) }
    if (state.scrub == null) Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().subtitleObstacle().padding(start = 96.dp * scale, end = 96.dp * scale, bottom = 178.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalAlignment = Alignment.CenterVertically) {
        val belowTimeline = if (live) audio else timeline
        val showEpisodes = !live && title?.identity?.episode != null && playEpisode != null
        val showNext = !live && extras.nextEpisode != null && playEpisode != null
        val play = remember { FocusRequester() }; val episodes = state.episodesFocus; val next = remember { FocusRequester() }
        val star = remember { FocusRequester() }
        var starFocused by remember { mutableStateOf(false) }
        val restoreWithoutStar = favourite == null && starFocused
        LaunchedEffect(favourite?.input) {
            if (restoreWithoutStar && state.visible) (if (chooseSources != null) source else audio).focusWhenPlaced()
        }
        // Compose's geometric search prefers the full-width timeline over a neighbouring pill, so the row is chained explicitly.
        val chain = listOfNotNull(play.takeIf { !live }, episodes.takeIf { showEpisodes }, audio, source.takeIf { chooseSources != null }, star.takeIf { favourite != null }, next.takeIf { showNext })
        fun neighbours(own: FocusRequester): Pair<FocusRequester, FocusRequester> {
            val index = chain.indexOf(own)
            return (chain.getOrNull(index - 1) ?: FocusRequester.Cancel) to (chain.getOrNull(index + 1) ?: FocusRequester.Cancel)
        }
        if (!live) TvPlayerPill(if (paused) "Play" else "Pause", if (paused) Lucide.Play else Lucide.Pause, scale, belowTimeline, play, neighbours(play),
            minWidth = 160.dp * scale) { state.reveal(); toggle() }
        if (showEpisodes) TvPlayerPill("Episodes", Lucide.List, scale, belowTimeline, episodes, neighbours(episodes)) { state.showEpisodes = true }
        TvPlayerPill("Audio & subtitles", Lucide.Captions, scale, belowTimeline, audio, neighbours(audio)) { state.showTracks = true; state.interaction++ }
        if (chooseSources != null) TvPlayerPill("Source" + (extras.sourceQuality?.let { " · $it" } ?: ""), Lucide.SlidersHorizontal, scale, belowTimeline, source, neighbours(source), activate = chooseSources)
        if (favourite != null) key(favourite.input) {
            TvPlayerFavourite(favourite, star, neighbours(star), audio, scale, focused = { starFocused = it }) {
                if (state.visible && !state.showTracks && !state.showEpisodes && state.sync == null) {
                    state.interaction++
                    favourite.toggle()
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (showNext && extras.nextEpisode != null && playEpisode != null) {
            val upcoming = extras.nextEpisode
            val play = playEpisode
            TvPlayerPill("Next episode", Lucide.SkipForward, scale, belowTimeline, next, neighbours(next), pending = upcoming.isPlayPending()) { play(upcoming) }
        }
    }
    if (!live) TvPlaybackTimeline(state, extras, scale, timeline, audio, previewCommand)
}

private data class FavouritePress(val key: Key, val start: Long?, val canActivate: Boolean)

@Composable
private fun TvPlayerFavourite(favourite: TvLiveFavourite, requester: FocusRequester, sides: Pair<FocusRequester, FocusRequester>,
    audio: FocusRequester, scale: Float, focused: (Boolean) -> Unit, toggle: () -> Unit) {
    val release = LocalTvHoldRelease.current
    var held by remember { mutableStateOf<FavouritePress?>(null) }
    fun cancelPress() {
        held?.let { release?.take(it.key, it.start) }
        held = null
    }
    DisposableEffect(release) { onDispose { cancelPress() } }
    val label = favouriteActionLabel(favourite.saved)
    val saving = if (favourite.pending) stringResource(if (favourite.saved) Res.string.favourite_saving_on else Res.string.favourite_saving_off) else null
    val activate = { if (!favourite.pending) toggle() }
    val pending by rememberUpdatedState(favourite.pending)
    TvGlassAction(Modifier.size(56.dp * scale)
        .focusProperties { left = sides.first; right = sides.second; up = FocusRequester.Cancel }
        .onFocusChanged { focused(it.isFocused); if (!it.isFocused) cancelPress() }
        .onPreviewKeyEvent { event ->
            if (event.key !in TvOkKeys) return@onPreviewKeyEvent false
            when (event.type) {
                KeyEventType.KeyDown -> {
                    val start = event.tvPressStart()
                    if (!event.isCancelledOrRepeatedTvPress() && (held == null || start != null && start != held?.start))
                        held = FavouritePress(event.key, start, !favourite.pending)
                }
                KeyEventType.KeyUp -> held?.takeIf { it.key == event.key }?.let { press ->
                    held = null
                    if (press.canActivate && !event.isCancelledOrRepeatedTvPress()) activate()
                }
            }
            true
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (pending) {
                    down.consume()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
        }
        .semantics {
            contentDescription = label
            if (saving != null) {
                stateDescription = saving
                liveRegion = LiveRegionMode.Polite
                disabled()
            }
        }, scale, requester = requester, down = audio, activate = activate,
        cornerRadius = 28.dp * scale, background = Color.White.copy(alpha = .16f), contentPadding = PaddingValues(0.dp),
        checked = favourite.saved, restingInk = if (favourite.saved) Palette.accent else Palette.text, keyPressed = held?.canActivate == true) {
        Icon(favouriteStarPainter(favourite.saved), null, Modifier.size(24.dp * scale), it)
    }
}

@Composable
private fun TvPlayerPill(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, scale: Float,
    down: FocusRequester, requester: FocusRequester, sides: Pair<FocusRequester, FocusRequester>, pending: Boolean = false,
    minWidth: Dp = Dp.Unspecified, activate: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    TvGlassAction(Modifier.heightIn(min = 56.dp * scale).widthIn(min = minWidth, max = 560.dp * scale).focusProperties { left = sides.first; right = sides.second }
        .onFocusLook { focused = it }, scale, requester = requester, down = down, activate = activate,
        cornerRadius = 28.dp * scale, background = Color.White.copy(alpha = .16f)) {
        if (pending) PendingActionSpinner(Modifier.size(24.dp * scale), size = 24.dp * scale, strokeWidth = 3.dp * scale, color = it)
        else Icon(icon, null, Modifier.size(24.dp * scale), it)
        Spacer(Modifier.width(10.dp * scale))
        Text(label, Modifier.readsInFull(focused), color = it, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
