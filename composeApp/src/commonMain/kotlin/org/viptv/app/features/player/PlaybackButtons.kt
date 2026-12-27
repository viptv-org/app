package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.Palette
import org.viptv.app.components.InputMenu
import org.viptv.app.components.Motion
import org.viptv.app.components.TextButton
import org.viptv.app.components.IconButton
import org.viptv.app.components.DropdownMenuItem
import org.viptv.app.components.hoverFill
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.pressScale

internal val CompactButtonsBelow = 1000.dp
private val SourceLabelWidth = 200.dp

@Composable
internal fun PlaybackButtons(paused: Boolean, toggle: () -> Unit, skip: (Long) -> Unit, volume: Float,
    setVolume: (Float) -> Unit, speed: Double, setSpeed: (Double) -> Unit, tracks: () -> Unit, seekEnabled: Boolean = true,
    streams: (() -> Unit)? = null, streamLabel: String? = null,
    streamsFocus: FocusRequester? = null, streamsFocusedChanged: ((Boolean) -> Unit)? = null,
    next: (() -> Unit)? = null, nextEnabled: Boolean = false,
    episodes: (() -> Unit)? = null, episodesEnabled: Boolean = false,
    fill: Boolean = false, toggleFill: () -> Unit = {},
    fullscreen: Boolean = false, toggleFullscreen: (() -> Unit)? = null,
    pictureInPicture: Boolean = false, togglePictureInPicture: (() -> Unit)? = null, pictureInPictureEnabled: Boolean = true,
    menuOpenChanged: (Boolean) -> Unit = {},
    toggleMute: (() -> Unit)? = null,
    live: Boolean = false,
    previousChannel: (() -> Unit)? = null,
    nextChannel: (() -> Unit)? = null, tracksFocus: FocusRequester? = null, episodesFocus: FocusRequester? = null) {
    var speeds by remember { mutableStateOf(false) }
    DisposableEffect(speeds) {
        menuOpenChanged(speeds)
        onDispose { if (speeds) menuOpenChanged(false) }
    }
    val playPause: @Composable () -> Unit = {
        IconButton(onClick = toggle, pressedScale = Motion.control) {
            if (paused) Icon(painterResource(Res.drawable.ic_play_zip), "Play", Modifier.size(24.dp))
            else Icon(Lucide.Pause, "Pause", Modifier.size(24.dp))
        }
    }
    val skipBack: @Composable () -> Unit = {
        if (!live) IconButton(onClick = { skip(-10000) }, enabled = seekEnabled, pressedScale = Motion.control) { PlaybackSkipIcon(false, 22.dp) }
    }
    val skipForward: @Composable () -> Unit = {
        if (!live) IconButton(onClick = { skip(10000) }, enabled = seekEnabled, pressedScale = Motion.control) { PlaybackSkipIcon(true, 22.dp) }
    }
    val previousChannelAction: @Composable () -> Unit = {
        previousChannel?.let { IconButton(onClick = it, pressedScale = Motion.control) { Icon(Lucide.ChevronDown, "Previous channel", Modifier.size(22.dp)) } }
    }
    val nextChannelAction: @Composable () -> Unit = {
        nextChannel?.let { IconButton(onClick = it, pressedScale = Motion.control) { Icon(Lucide.ChevronUp, "Next channel", Modifier.size(22.dp)) } }
    }
    val nextAction: @Composable () -> Unit = {
        next?.let { IconButton(onClick = it, enabled = nextEnabled, pressedScale = Motion.control) { Icon(Lucide.SkipForward, "Next episode", Modifier.size(22.dp)) } }
    }
    val muteAction: @Composable () -> Unit = {
        IconButton(onClick = { toggleMute?.invoke() ?: setVolume(if (volume == 0f) 1f else 0f) }, pressedScale = Motion.control) {
            Icon(if (volume == 0f) Lucide.VolumeX else Lucide.Volume2, "Mute or unmute", Modifier.size(22.dp))
        }
    }
    val episodesAction: @Composable () -> Unit = {
        episodes?.let { action -> TextButton(action, modifier = episodesFocus?.let { Modifier.focusRequester(it) } ?: Modifier, enabled = episodesEnabled, pressedScale = Motion.control) {
            Icon(Lucide.List, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Episodes")
        } }
    }
    val episodesIcon: @Composable () -> Unit = {
        episodes?.let { action -> IconButton(onClick = action, modifier = episodesFocus?.let { Modifier.focusRequester(it) } ?: Modifier, enabled = episodesEnabled, pressedScale = Motion.control) { Icon(Lucide.List, "Episodes", Modifier.size(22.dp)) } }
    }
    val streamsAction: @Composable (Modifier) -> Unit = { modifier ->
        streams?.let { action ->
            val shape = modifier.widthIn(max = SourceLabelWidth)
                .then(if (streamsFocus != null) Modifier.focusRequester(streamsFocus) else Modifier)
                .then(if (streamsFocusedChanged != null) Modifier.onFocusChanged { streamsFocusedChanged(it.isFocused) } else Modifier)
            TextButton(onClick = action, modifier = shape, pressedScale = Motion.control) {
                Icon(Lucide.Layers, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(streamLabel ?: "Streams", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val tracksAction: @Composable () -> Unit = {
        IconButton(onClick = tracks, modifier = tracksFocus?.let { Modifier.focusRequester(it) } ?: Modifier, pressedScale = Motion.control) { Icon(Lucide.Captions, "Audio and subtitles", Modifier.size(22.dp)) }
    }
    val speedAction: @Composable () -> Unit = {
        if (!live) Box {
            TextButton(onClick = { speeds = true }, pressedScale = Motion.control) { Text(playbackSpeed(speed)) }
            InputMenu(speeds, onDismissRequest = { speeds = false }) {
                listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0).forEach { choice ->
                    DropdownMenuItem(text = { Text(playbackSpeed(choice)) }, onClick = { setSpeed(choice); speeds = false })
                }
            }
        }
    }
    val fullscreenAction: @Composable () -> Unit = {
        toggleFullscreen?.let { PlaybackFullscreen(fullscreen, it) }
    }
    val pictureInPictureAction: @Composable () -> Unit = {
        togglePictureInPicture?.let { PlaybackPictureInPicture(pictureInPicture, it, pictureInPictureEnabled) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < CompactButtonsBelow) Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                if (live) { previousChannelAction(); playPause(); nextChannelAction(); pictureInPictureAction(); muteAction() }
                else { skipBack(); playPause(); skipForward(); nextAction(); pictureInPictureAction(); muteAction() }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                episodesIcon()
                if (streams != null) streamsAction(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                tracksAction(); speedAction(); PlaybackFitFill(fill, toggleFill)
                if (org.viptv.app.player.LocalPlayerAirPlay.current?.available == true) org.viptv.app.cast.CastButton(org.viptv.app.cast.CastButtonStyle.Player)
                fullscreenAction()
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (live) { previousChannelAction(); playPause(); nextChannelAction() }
            else { skipBack(); playPause(); skipForward(); nextAction() }
            Spacer(Modifier.weight(1f))
            episodesAction(); streamsAction(Modifier); tracksAction(); muteAction()
            PlaybackSlider(volume, setVolume, Modifier.width(90.dp), accent = Palette.text, label = "Volume")
            speedAction(); PlaybackFitFill(fill, toggleFill); org.viptv.app.cast.CastButton(org.viptv.app.cast.CastButtonStyle.Player); pictureInPictureAction(); fullscreenAction()
        }
    }
}

@Composable
internal fun PlaybackFullscreen(fullscreen: Boolean, toggle: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val container = hoverFill(interaction, if (fullscreen) Palette.accent.copy(alpha = 0.16f) else Color.Transparent)
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(container)
            .pressScale(interaction, Motion.control)
            .pointerToggleable(fullscreen, interaction, null, shape = CircleShape, onValueChange = { toggle() }),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (fullscreen) Lucide.Minimize else Lucide.Maximize, if (fullscreen) "Exit fullscreen" else "Enter fullscreen",
            Modifier.size(22.dp), tint = if (fullscreen) Palette.accent else Palette.text)
    }
}

@Composable
internal fun PlaybackPictureInPicture(pictureInPicture: Boolean, toggle: () -> Unit, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val container = hoverFill(interaction, if (pictureInPicture) Palette.accent.copy(alpha = 0.16f) else Color.Transparent)
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(container)
            .pressScale(interaction, Motion.control)
            .pointerToggleable(pictureInPicture, interaction, null, enabled, shape = CircleShape, onValueChange = { toggle() }),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Lucide.PictureInPicture, if (pictureInPicture) "Exit picture in picture" else "Enter picture in picture",
            Modifier.size(22.dp), tint = when { pictureInPicture -> Palette.accent; enabled -> Palette.text; else -> Palette.text.copy(alpha = 0.38f) })
    }
}

@Composable
internal fun PlaybackFitFill(fill: Boolean, toggle: () -> Unit) {
    TextButton(
        onClick = toggle,
        modifier = Modifier.semantics {
            contentDescription = if (fill) "Fit video" else "Fill video"
            toggleableState = if (fill) ToggleableState.On else ToggleableState.Off
        },
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (fill) Palette.accent.copy(alpha = 0.16f) else Color.Transparent,
            contentColor = if (fill) Palette.accent else Palette.text,
        ),
        pressedScale = Motion.control,
    ) {
        Text(if (fill) "Fill" else "Fit", maxLines = 1)
    }
}