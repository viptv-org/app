package org.viptv.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.Button
import org.viptv.app.components.CardPicture
import org.viptv.app.components.Motion
import org.viptv.app.components.caption
import org.viptv.app.components.favouriteStarPainter
import org.viptv.app.components.frameDelay
import org.viptv.app.components.hoverFill
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.motionSpec
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.pressScale
import org.viptv.app.player.BufferedRange
import org.viptv.app.player.placeOnTheBar
import org.viptv.app.player.subtitleObstacle
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal const val MiniControlsTag = "mini-player-controls"
internal const val MiniPromptTag = "mini-player-prompt"
internal const val MiniNoticeTag = "mini-player-notice"
internal const val miniKeysShowMillis = 4_000L

internal class MiniPlayback(
    val title: String,
    val line: String?,
    val live: Boolean,
    val paused: Boolean,
    val positionMillis: Long,
    val durationMillis: Long?,
    val buffered: List<BufferedRange>,
    val skips: List<TvSkipRange>,
    val volume: Float,
    val subtitles: Boolean?,
    val favourite: TvLiveFavourite?,
    val stage: MiniStage,
    val skip: SkipRun?,
    val skipped: SkipRun?,
    val notice: String?,
)

internal sealed interface MiniStage {
    data object Picture : MiniStage
    class Waiting(val covered: Boolean, val label: String? = null) : MiniStage
    class Failed(val headline: String) : MiniStage
    class UpNext(val next: Card, val countdown: NextEpisodeCountdown) : MiniStage
    class StillWatching(val next: Card, val show: String?) : MiniStage
}

internal class MiniActions(
    val toggle: () -> Unit,
    val seek: (Long) -> Unit,
    val seekBy: (Long) -> Unit,
    val volume: (Float) -> Unit,
    val volumeBy: (Int) -> Unit,
    val mute: () -> Unit,
    val subtitles: () -> Unit,
    val previousChannel: (() -> Unit)?,
    val nextChannel: (() -> Unit)?,
    val skip: (SkipRun) -> Unit,
    val undo: (SkipRun) -> Unit,
    val playNext: () -> Unit,
    val credits: () -> Unit,
)

@Stable
internal class MiniControls {
    var shown by mutableStateOf(false); internal set
    var focused by mutableStateOf(false); internal set
    val first = FocusRequester()
    internal var keys by mutableIntStateOf(0)
    internal var enters by mutableIntStateOf(0)
    fun byKey() { keys++ }
    fun enter() { keys++; enters++ }
}

@Composable
internal fun MiniPlayerOverlay(mini: MiniPlayer, controls: MiniControls, playback: MiniPlayback, actions: MiniActions) {
    val hover = remember { MutableInteractionSource() }
    val over by hover.collectIsHoveredAsState()
    val keyboard = isKeyboardFocusVisible()
    var byKeys by remember { mutableStateOf(false) }
    LaunchedEffect(controls.keys) {
        if (controls.keys == 0) return@LaunchedEffect
        byKeys = true
        frameDelay(miniKeysShowMillis)
        byKeys = false
    }
    val shown = over || mini.held || byKeys || controls.focused && keyboard
    SideEffect { controls.shown = shown }
    LaunchedEffect(controls.enters) { if (controls.enters > 0) controls.first.focusWhenPlaced() }
    val latestActions by rememberUpdatedState(actions)
    val countdown = (playback.stage as? MiniStage.UpNext)?.countdown
    BoxWithConstraints(Modifier.fillMaxSize().hoverable(hover).then(countdown?.let { Modifier.cancelsCountdown(it) } ?: Modifier).pointerInput(Unit) {
        awaitPointerEventScope {
            var turned = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Scroll) continue
                turned -= event.changes.fold(0f) { sum, change -> sum + change.scrollDelta.y }
                event.changes.forEach { it.consume() }
                val steps = turned.toInt()
                if (steps != 0) { turned -= steps; latestActions.volumeBy(steps) }
            }
        }
    }) {
        val size = miniSize(maxWidth)
        val small = size == MiniSize.Small
        val stage = playback.stage
        val plays = stage == MiniStage.Picture || stage is MiniStage.Waiting && !stage.covered
        if (stage is MiniStage.Waiting && stage.covered || stage is MiniStage.Failed) Box(Modifier.fillMaxSize().background(Palette.background))
        Box(Modifier.fillMaxSize().pointerClickable(remember { MutableInteractionSource() }, null,
            onClickLabel = if (playback.paused) "Play" else "Pause", onDoubleClick = mini::openPlayer) { if (plays) actions.toggle() })
        with(mini) { Grips() }
        when (stage) {
            is MiniStage.Waiting -> if (stage.label != null && !small) LiveReconnectingNotice(stage.label, Modifier.align(Alignment.Center).padding(horizontal = 14.dp))
                else if (!small || playback.notice == null) CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = Palette.text, strokeWidth = 3.dp)
            is MiniStage.Failed -> MiniFailure(stage.headline, mini::openPlayer)
            is MiniStage.UpNext -> MiniUpNext(stage.next, stage.countdown, small, actions.playNext, actions.credits)
            is MiniStage.StillWatching -> MiniStillWatching(stage.next, stage.show, small, actions.playNext, mini::backToShow)
            MiniStage.Picture -> Unit
        }
        AnimatedVisibility(shown, Modifier.fillMaxSize(), enter = fadeIn(motionSpec(tween(Motion.arrive, easing = Motion.standard))),
            exit = fadeOut(motionSpec(tween(Motion.leave, easing = Motion.exit)))) {
            Box(Modifier.fillMaxSize().testTag(MiniControlsTag).onFocusChanged { controls.focused = it.hasFocus }) {
                DisposableEffect(Unit) { onDispose { controls.focused = false } }
                if (plays) MiniShade()
                if (plays) MiniBottom(playback, actions, mini, size, controls.first, Modifier.align(Alignment.BottomCenter))
                MiniTop(playback.title.takeIf { !small && plays }, playback.line, small, mini, controls.first.takeIf { !plays }, Modifier.align(Alignment.TopCenter))
            }
        }
        if (stage == MiniStage.Picture) {
            val bottom = when { shown && small -> 52.dp; shown -> 76.dp; small -> 44.dp; else -> 60.dp }
            if (playback.skipped != null) MiniSkipped(playback.skipped, bottom) { actions.undo(playback.skipped) }
            else if (playback.skip != null) MiniPrimary(playback.skip.label, Modifier.align(Alignment.BottomEnd).padding(end = if (small) 10.dp else 14.dp, bottom = bottom),
                small, icon = Lucide.SkipForward) { actions.skip(playback.skip) }
        }
        playback.notice?.takeIf { stage !is MiniStage.Failed }?.let { MiniNotice(it, if (small) 36.dp else 48.dp) }
    }
}

@Composable
private fun MiniShade() = Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .66f), .32f to Color.Transparent,
    .5f to Color.Transparent, 1f to Color.Black.copy(alpha = .86f))))

@Composable
private fun MiniTop(title: String?, line: String?, small: Boolean, mini: MiniPlayer, first: FocusRequester?, modifier: Modifier) {
    val edge = if (small) 6.dp else 8.dp
    Row(modifier.fillMaxWidth().padding(start = 14.dp, top = edge, end = edge)) {
        if (title != null) Column(Modifier.weight(1f).padding(top = 5.dp, end = 8.dp)) {
            MiniText(title, 14, 18, FontWeight.SemiBold)
            line?.let { MiniText(it, 12, 16, FontWeight.Medium, Palette.secondary) }
        } else Spacer(Modifier.weight(1f))
        MiniButton("Open in player", if (small) 26.dp else 32.dp, mini::openPlayer, first?.let { Modifier.focusRequester(it) } ?: Modifier) {
            Icon(Lucide.Maximize2, "Open in player", Modifier.size(if (small) 14.dp else 17.dp))
        }
        MiniButton("Close", if (small) 26.dp else 32.dp, mini::close) { Icon(Lucide.X, "Close", Modifier.size(if (small) 15.dp else 18.dp)) }
    }
}

@Composable
private fun MiniBottom(playback: MiniPlayback, actions: MiniActions, mini: MiniPlayer, size: MiniSize, first: FocusRequester, modifier: Modifier) {
    val small = size == MiniSize.Small
    var aimed by remember { mutableStateOf<Long?>(null) }
    val row = miniRow(size, playback.live, channels = actions.previousChannel != null && actions.nextChannel != null,
        subtitles = playback.subtitles != null, favourite = playback.favourite != null, onTop = mini.onTop != null)
    Column(modifier.fillMaxWidth().subtitleObstacle().padding(start = if (small) 8.dp else 12.dp, end = if (small) 8.dp else 12.dp, bottom = if (small) 7.dp else 10.dp)) {
        if (!playback.live) MiniTimeline(playback, !small, { aimed = it }, actions.seek)
        Row(Modifier.fillMaxWidth().padding(top = if (playback.live) 0.dp else if (small) 1.dp else 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            row.start.forEach { MiniRowControl(it, playback, actions, mini, small, first, aimed) }
            Spacer(Modifier.weight(1f))
            row.end.forEach { MiniRowControl(it, playback, actions, mini, small, first, aimed) }
        }
    }
}

@Composable
private fun MiniRowControl(control: MiniControl, playback: MiniPlayback, actions: MiniActions, mini: MiniPlayer, small: Boolean, first: FocusRequester, aimed: Long?) {
    val round = if (small) 28.dp else 34.dp
    val glyph = Modifier.size(if (small) 16.dp else 19.dp)
    when (control) {
        MiniControl.Play -> MiniButton(if (playback.paused) "Play" else "Pause", if (small) 28.dp else 40.dp, actions.toggle,
            Modifier.padding(end = if (small) 2.dp else 4.dp).focusRequester(first), fill = Palette.accent, ink = Palette.background) {
            val mark = Modifier.size(if (small) 14.dp else 20.dp)
            if (playback.paused) Icon(painterResource(Res.drawable.ic_play_zip), "Play", mark) else Icon(Lucide.Pause, "Pause", mark)
        }
        MiniControl.Back -> MiniButton("Back 10 seconds", round, { actions.seekBy(-DesktopJumpSeekMillis) }) { PlaybackSkipIcon(false, if (small) 16.dp else 19.dp) }
        MiniControl.Forward -> MiniButton("Forward 10 seconds", round, { actions.seekBy(DesktopJumpSeekMillis) }) { PlaybackSkipIcon(true, if (small) 16.dp else 19.dp) }
        MiniControl.PreviousChannel -> MiniButton("Previous channel", round, { actions.previousChannel?.invoke() }) { Icon(Lucide.ChevronDown, "Previous channel", glyph) }
        MiniControl.NextChannel -> MiniButton("Next channel", round, { actions.nextChannel?.invoke() }) { Icon(Lucide.ChevronUp, "Next channel", glyph) }
        MiniControl.Mute -> MiniButton("Mute or unmute", round, actions.mute) { Icon(if (playback.volume == 0f) Lucide.VolumeX else Lucide.Volume2, "Mute or unmute", glyph) }
        MiniControl.Volume -> PlaybackSlider(playback.volume, actions.volume, Modifier.padding(start = 4.dp, end = 12.dp).width(58.dp).height(34.dp), accent = Palette.text, label = "Volume")
        MiniControl.Time -> Text(playbackTime(aimed ?: playback.positionMillis), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
        MiniControl.Live -> LiveIndicatorPill()
        MiniControl.Subtitles -> MiniToggle("Subtitles", playback.subtitles == true, round, actions.subtitles) { Icon(Lucide.Captions, "Subtitles", glyph) }
        MiniControl.Favourite -> playback.favourite?.let { favourite ->
            MiniToggle("Favourite channel", favourite.saved, round, favourite.toggle) { Icon(favouriteStarPainter(favourite.saved), "Favourite channel", glyph) }
        }
        MiniControl.OnTop -> MiniToggle("Keep on top", mini.onTop == true, round, mini::toggleOnTop) { Icon(Lucide.Pin, "Keep on top", Modifier.size(18.dp)) }
    }
}

@Composable
private fun MiniButton(label: String, size: Dp, click: () -> Unit, modifier: Modifier = Modifier, fill: Color = Color.Transparent, ink: Color = Palette.text, icon: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(modifier.size(size).clip(CircleShape).background(hoverFill(interaction, fill)).pressScale(interaction, Motion.control)
        .pointerClickable(interaction, null, onClickLabel = label, role = Role.Button, shape = CircleShape) { click() }, contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides ink, content = icon)
    }
}

@Composable
private fun MiniToggle(label: String, on: Boolean, size: Dp, toggle: () -> Unit, icon: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val ink = if (on) Palette.accent else Palette.text
    Box(Modifier.size(size).clip(CircleShape).background(hoverFill(interaction, if (on) Palette.accent.copy(alpha = .16f) else Color.Transparent))
        .pressScale(interaction, Motion.control)
        .pointerToggleable(on, interaction, null, role = Role.Switch, shape = CircleShape) { toggle() }.testTag(label), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides ink, content = icon)
    }
}

@Composable
private fun MiniTimeline(playback: MiniPlayback, knob: Boolean, aim: (Long?) -> Unit, seek: (Long) -> Unit) {
    val length = playback.durationMillis?.takeIf { it > 0 }
    val latestLength by rememberUpdatedState(length)
    val latestPosition by rememberUpdatedState(playback.positionMillis)
    val latestSeek by rememberUpdatedState(seek)
    val latestAim by rememberUpdatedState(aim)
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    var scrub by remember { mutableStateOf<Float?>(null) }
    var bar by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun at(fraction: Float) = latestLength?.let { placeOnTheBar(fraction, latestPosition, it) }
    val played = scrub ?: length?.let { (playback.positionMillis.toDouble() / it).toFloat().coerceIn(0f, 1f) } ?: 0f
    BoxWithConstraints(Modifier.fillMaxWidth().height(14.dp).onPlaced { bar = it }.semantics {
        contentDescription = "Playback position"
        progressBarRangeInfo = ProgressBarRangeInfo(played, 0f..1f)
        setProgress { value -> at(value)?.let { latestSeek(it); true } ?: false }
    }.pointerInput(rightToLeft) {
        seekGestures(rightToLeft, rootX = { bar?.localToRoot(it)?.x ?: it.x }, held = { if (!it) latestAim(null) },
            follow = { scrub = it; latestAim(it?.let(::at)) }, edge = 0.dp) { at(it)?.let(latestSeek) }
    }, contentAlignment = Alignment.CenterStart) {
        val width = maxWidth
        BoxWithConstraints(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(TimelineTrack)) {
            bufferedFractions(playback.buffered, length).forEach { (start, end) -> TimelineBarSpan(start, end, TimelineBuffered) }
            TimelineBarSpan(0f, played, Palette.accent)
            playback.skips.timelineSegments(length).forEach { TimelineBarSpan(it.startFraction, it.endFraction, it.color) }
        }
        if (knob && length != null) Box(Modifier.offset(x = (width * played - 6.dp).coerceIn(0.dp, width - 12.dp)).size(12.dp).background(Color.White, CircleShape))
    }
}

@Composable
private fun MiniText(text: String, size: Int, line: Int, weight: FontWeight, color: Color = Palette.text, lines: Int = 1, modifier: Modifier = Modifier, align: TextAlign? = null) =
    Text(text, modifier, color = color, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align)

@Composable
private fun MiniPrimary(label: String, modifier: Modifier, small: Boolean, primary: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, click: () -> Unit) =
    Button(click, modifier.height(if (small) 32.dp else 36.dp), shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = if (small) 12.dp else 14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (primary) Palette.text else Palette.raised, contentColor = if (primary) Palette.background else Palette.text)) {
        if (icon != null) { Icon(icon, null, Modifier.size(16.dp)); Spacer(Modifier.width(7.dp)) }
        Text(label, fontSize = if (small) 12.sp else 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }

@Composable
private fun BoxScope.MiniSkipped(skip: SkipRun, bottom: Dp, undo: () -> Unit) = Row(Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = bottom)
    .clip(RoundedCornerShape(10.dp)).background(Palette.raised).padding(start = 12.dp, end = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
    verticalAlignment = Alignment.CenterVertically) {
    MiniText(skip.skippedLabel, 13, 18, FontWeight.SemiBold)
    Box(Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).pointerClickable(onClick = undo).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        MiniText(undoSkipLabel, 13, 18, FontWeight.Bold, Palette.accent)
    }
}

@Composable
private fun BoxScope.MiniNotice(text: String, top: Dp) = Box(Modifier.align(Alignment.TopCenter).padding(top = top, start = 10.dp, end = 10.dp)
    .clip(RoundedCornerShape(16.dp)).background(Color(0xFF161618).copy(alpha = .9f)).testTag(MiniNoticeTag).semantics { liveRegion = LiveRegionMode.Polite }
    .padding(horizontal = 12.dp, vertical = 6.dp)) {
    MiniText(text, 12, 16, FontWeight.Medium, lines = 2, align = TextAlign.Center)
}

@Composable
private fun MiniFailure(headline: String, openPlayer: () -> Unit) = Column(Modifier.fillMaxSize().padding(horizontal = 14.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    MiniText(headline, 14, 18, FontWeight.Bold, lines = 2, align = TextAlign.Center)
    MiniPrimary("Open in player", Modifier, small = true, click = openPlayer)
}

@Composable
private fun BoxScope.MiniUpNext(next: Card, countdown: NextEpisodeCountdown, small: Boolean, play: () -> Unit, credits: () -> Unit) {
    val label = if (countdown.running) nextEpisodeCountdownLabel(countdown.secondsLeft) else "Next episode"
    MiniShade()
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(if (small) 10.dp else 14.dp).testTag(MiniPromptTag)) {
        if (small) MiniText(next.title, 13, 17, FontWeight.Bold) else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(112.dp, 63.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface)) { CardPicture(next, null) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                MiniText("Up next", 12, 16, FontWeight.SemiBold, Palette.secondary)
                MiniText(next.title, 15, 19, FontWeight.Bold)
                listOfNotNull(next.identity.episode?.caption(), next.metadata?.runtime_minutes?.let { "${it}m" }).joinToString(" · ").ifBlank { null }
                    ?.let { MiniText(it, 12, 16, FontWeight.Normal, Palette.secondary) }
            }
        }
        Row(Modifier.padding(top = if (small) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 6.dp else 8.dp)) {
            MiniPrimary(label, Modifier, small, click = play)
            if (small) MiniButton("Watch credits", 28.dp, credits) { Icon(Lucide.X, "Watch credits", Modifier.size(15.dp)) }
            else MiniPrimary("Watch credits", Modifier, small = false, primary = false, click = credits)
        }
    }
}

@Composable
private fun BoxScope.MiniStillWatching(next: Card, show: String?, small: Boolean, keep: () -> Unit, back: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .78f)))
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(if (small) 10.dp else 14.dp).testTag(StillWatchingPromptTag)) {
        MiniText(stillWatchingQuestion(show.takeUnless { small }), if (small) 13 else 15, if (small) 17 else 19, FontWeight.Bold, lines = 2)
        if (!small) MiniText(stillWatchingEpisodeLine(next), 12, 16, FontWeight.Normal, Palette.secondary)
        Row(Modifier.padding(top = if (small) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 6.dp else 8.dp)) {
            MiniPrimary("Continue watching", Modifier, small, click = keep)
            if (small) MiniButton("Back to the show", 28.dp, back) { Icon(Lucide.X, "Back to the show", Modifier.size(15.dp)) }
            else MiniPrimary("Back to the show", Modifier, small = false, primary = false, click = back)
        }
    }
}
