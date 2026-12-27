package org.viptv.app.features.player

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.Palette
import org.viptv.app.components.InputMenu
import org.viptv.app.components.Motion
import org.viptv.app.components.PlayerTextScaleCap
import org.viptv.app.components.TextButton
import org.viptv.app.components.IconButton
import org.viptv.app.components.DropdownMenuItem
import org.viptv.app.components.pressScale

@Composable
internal fun PhoneTransport(paused: Boolean, toggle: () -> Unit, skip: (Long) -> Unit, seekEnabled: Boolean = true, buffering: Boolean = false,
    previousChannel: (() -> Unit)? = null, nextChannel: (() -> Unit)? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (seekEnabled) IconButton(enabled = true, onClick = { skip(-10000) }, modifier = Modifier.size(56.dp), pressedScale = Motion.control) {
            PlaybackSkipIcon(false, 34.dp)
        } else previousChannel?.let { action -> IconButton(onClick = action, modifier = Modifier.size(56.dp), pressedScale = Motion.control) {
            Icon(Lucide.ChevronDown, "Previous channel", Modifier.size(30.dp))
        } }
        val toggleSource = remember { MutableInteractionSource() }
        Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            if (buffering) CircularProgressIndicator(Modifier.requiredSize(84.dp).testTag(TransportBufferingTag), color = Palette.text, strokeWidth = 3.dp)
            FilledIconButton(onClick = toggle, modifier = Modifier.size(72.dp).pressScale(toggleSource, Motion.control),
                interactionSource = toggleSource,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.raised.copy(alpha = 0.8f), contentColor = Palette.text)) {
                if (paused) Icon(painterResource(Res.drawable.ic_play_zip), "Play", Modifier.size(28.dp))
                else Icon(Lucide.Pause, "Pause", Modifier.size(28.dp))
            }
        }
        if (seekEnabled) IconButton(enabled = true, onClick = { skip(10000) }, modifier = Modifier.size(56.dp), pressedScale = Motion.control) {
            PlaybackSkipIcon(true, 34.dp)
        } else nextChannel?.let { action -> IconButton(onClick = action, modifier = Modifier.size(56.dp), pressedScale = Motion.control) {
            Icon(Lucide.ChevronUp, "Next channel", Modifier.size(30.dp))
        } }
    }
}

internal fun transportTop(available: Int, transport: Int, chrome: Int, gap: Int): Int {
    val centred = (available - transport) / 2
    return if (chrome > 0) minOf(centred, available - chrome - gap - transport) else centred
}

internal val TransportHeight = 72.dp
internal val TransportChromeGap = 12.dp
internal const val TransportBufferingTag = "transport-buffering"
internal const val PlayerChromeTag = "player-chrome"

@Composable
internal fun CentredClearOfChrome(chromeHeight: Dp, insets: WindowInsets, modifier: Modifier = Modifier,
    headerBottom: Float = 0f, content: @Composable () -> Unit) =
    Layout(content, modifier) { measurables, constraints ->
        val placeable = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val gap = TransportChromeGap.roundToPx()
        val chrome = chromeHeight.roundToPx()
        val header = if (headerBottom.isFinite()) headerBottom.roundToInt().coerceAtLeast(0) else 0
        val available = constraints.maxHeight
        val height = placeable.height
        val room = available - chrome - header
        val y = when {
            room <= height -> header
            room >= height + 2 * gap -> transportTop(available, height, chrome, gap).coerceIn(header + gap, available - chrome - gap - height)
            else -> header + (room - height) / 2
        }
        val left = insets.getLeft(this, layoutDirection)
        val right = constraints.maxWidth - insets.getRight(this, layoutDirection) - placeable.width
        val x = ((constraints.maxWidth - placeable.width) / 2).coerceAtMost(right).coerceAtLeast(left)
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(x, y)
        }
    }

private val ToolRowWidthNeedingNoWrap = 342.dp

@Composable
internal fun PhonePlaybackToolbar(speed: Double, setSpeed: (Double) -> Unit, lock: () -> Unit, tracks: () -> Unit,
    episodes: (() -> Unit)? = null, episodesEnabled: Boolean = false, next: (() -> Unit)? = null,
    nextEnabled: Boolean = false, episodesFocus: FocusRequester? = null, nextFocus: FocusRequester? = null,
    fill: Boolean = false, toggleFill: () -> Unit = {},
    live: Boolean = false, streams: (() -> Unit)? = null,
    streamsFocus: FocusRequester? = null, streamsFocusedChanged: ((Boolean) -> Unit)? = null, tracksFocus: FocusRequester? = null) {
    var speeds by remember { mutableStateOf(false) }
    val episodeAction: @Composable () -> Unit = {
        if (episodes != null) TextButton(episodes, enabled = episodesEnabled, pressedScale = Motion.control,
            modifier = episodesFocus?.let { Modifier.focusRequester(it) } ?: Modifier) {
            Icon(Lucide.List, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Episodes")
        }
    }
    val tracksAction: @Composable () -> Unit = {
        TextButton(onClick = tracks, modifier = tracksFocus?.let { Modifier.focusRequester(it) } ?: Modifier, pressedScale = Motion.control) {
            Icon(Lucide.Captions, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Audio & subtitles")
        }
    }
    val streamsAction: @Composable () -> Unit = {
        if (streams != null) {
            val modifier = Modifier
                .then(if (streamsFocus != null) Modifier.focusRequester(streamsFocus) else Modifier)
                .then(if (streamsFocusedChanged != null) Modifier.onFocusChanged { streamsFocusedChanged(it.isFocused) } else Modifier)
            TextButton(onClick = streams, modifier = modifier, pressedScale = Motion.control) {
                Icon(Lucide.Layers, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Streams")
            }
        }
    }
    val speedAction: @Composable () -> Unit = {
        if (!live) Box {
            TextButton(onClick = { speeds = true }, pressedScale = Motion.control) {
                Icon(Lucide.Gauge, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(playbackSpeed(speed))
            }
            InputMenu(speeds, onDismissRequest = { speeds = false }) {
                listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0).forEach { value ->
                    DropdownMenuItem(text = { Text(playbackSpeed(value)) }, onClick = { setSpeed(value); speeds = false })
                }
            }
        }
    }
    val lockAction: @Composable () -> Unit = {
        TextButton(onClick = lock, pressedScale = Motion.control) {
            Icon(Lucide.Lock, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Lock")
        }
    }
    val nextAction: @Composable () -> Unit = {
        if (next != null) TextButton(next, enabled = nextEnabled, pressedScale = Motion.control,
            modifier = nextFocus?.let { Modifier.focusRequester(it) } ?: Modifier) {
            Icon(Lucide.SkipForward, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Next episode")
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val labelled = maxWidth >= ToolRowWidthNeedingNoWrap * LocalDensity.current.fontScale.coerceAtMost(PlayerTextScaleCap)
        if (maxWidth < 600.dp) Column {
            if (labelled) Row { episodeAction(); tracksAction(); if (live) streamsAction() }
            else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) { episodeAction(); tracksAction(); if (live) streamsAction() }
            if (labelled) Row(Modifier.fillMaxWidth()) { speedAction(); lockAction(); PlaybackFitFill(fill, toggleFill); Spacer(Modifier.weight(1f)); nextAction() }
            else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                speedAction(); lockAction(); PlaybackFitFill(fill, toggleFill); Spacer(Modifier.weight(1f)); nextAction()
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            episodeAction(); tracksAction(); if (live) streamsAction(); speedAction(); lockAction(); PlaybackFitFill(fill, toggleFill); Spacer(Modifier.weight(1f)); nextAction()
        }
    }
}
