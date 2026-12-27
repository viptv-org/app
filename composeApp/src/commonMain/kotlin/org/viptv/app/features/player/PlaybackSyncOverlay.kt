package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Minus
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.X
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.dismissScrim
import org.viptv.app.components.frameDelay
import org.viptv.app.components.getsFocusBack
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.tvFocusOutline
import org.viptv.app.player.*
import org.viptv.app.theme.Palette

internal enum class SyncKind { Audio, Subtitle }
internal enum class SyncAction { Earlier, Later, Auto, Reset, Undo, Close }

internal class SyncFocusMemory {
    private val actions = mutableMapOf<SyncKind, Pair<Long, SyncAction>>()

    fun last(kind: SyncKind, scope: Long) = actions[kind]?.takeIf { it.first == scope }?.second ?: SyncAction.Earlier

    fun remember(kind: SyncKind, scope: Long, action: SyncAction) { actions[kind] = scope to action }
}

internal const val SUBTITLES_OFF = "Select subtitles first"
private const val FastRepeatAfterMillis = 1_500L
private val syncActivationKeys = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)

internal fun syncTitle(kind: SyncKind) = if (kind == SyncKind.Audio) "Audio sync" else "Subtitle sync"

@Composable
internal fun PlaybackSyncOverlay(kind: SyncKind, offsets: PlaybackOffsets, close: () -> Unit, modifier: Modifier = Modifier,
    scale: Float = 1f, tv: Boolean = false, phone: Boolean = false, focusMemory: SyncFocusMemory? = null) {
    val subtitle by offsets.subtitles.ui.collectAsState()
    val audio by offsets.audioUi.collectAsState()
    val support by offsets.supported.collectAsState()
    val hasAuto = kind == SyncKind.Subtitle
    val value = if (hasAuto) subtitle.appliedUs else audio.appliedUs
    val failed = if (hasAuto) subtitle.failed else audio.failed
    val applying = if (hasAuto) subtitle.applying else audio.applying
    val canUndo = if (hasAuto) subtitle.canUndo else audio.canUndo
    val status = if (hasAuto) subtitleTimingStatus(subtitle) else audioTimingStatus(audio)
    val hasSignedStatus = status.startsWith("Manual ") || status.startsWith("Synced ")
    val autoReason = if (hasAuto) automaticTimingReason(subtitle) else null
    val canAdjust = if (hasAuto) support.subtitles && subtitle.trackSelected else support.audio
    val canAuto = canAdjust && hasAuto && subtitle.trackCanBeAnalysed && subtitle.localAudioAvailable
    val experimental = canAuto && !subtitle.qualified || subtitle.experimental
    val requesters = remember { SyncAction.entries.associateWith { FocusRequester() } }
    val scope = rememberCoroutineScope()
    val latestClose by rememberUpdatedState(close)
    val timingScope = if (hasAuto) subtitle.scopeRevision else audio.scopeRevision
    val latestFocused: (SyncAction) -> Unit = { action -> focusMemory?.remember(kind, timingScope, action) }
    var direction by remember { mutableStateOf<Key?>(null) }
    var repeat by remember { mutableStateOf<Job?>(null) }
    var discreteKey by remember { mutableStateOf<Key?>(null) }
    var holding by remember { mutableStateOf(false) }
    var closeFocused by remember { mutableStateOf(false) }
    fun stopHold() {
        direction = null
        repeat?.cancel()
        repeat = null
        holding = false
    }
    val adjust = { step: Int, newGesture: Boolean ->
        if (hasAuto) offsets.subtitles.adjustManual(step * OFFSET_STEP_US, newGesture)
        else offsets.adjustAudio(step * OFFSET_STEP_US, newGesture)
    }
    fun startHold(step: Int) {
        latestFocused(if (step < 0) SyncAction.Earlier else SyncAction.Later)
        repeat?.cancel()
        holding = true
        adjust(step, true)
        repeat = scope.launch { repeatPlayerInput { held ->
            adjust(step * if (held >= FastRepeatAfterMillis) 5 else 1, false)
        } }
    }
    fun act(action: SyncAction) {
        if (action != SyncAction.Close) latestFocused(action)
        when (action) {
            SyncAction.Auto -> offsets.subtitles.resumeAutomatic()
            SyncAction.Reset -> if (hasAuto) offsets.resetSubtitle() else offsets.resetAudio()
            SyncAction.Undo -> if (hasAuto) offsets.subtitles.undo() else offsets.undoAudio()
            SyncAction.Close -> latestClose()
            SyncAction.Earlier -> adjust(-1, true)
            SyncAction.Later -> adjust(1, true)
        }
    }
    fun enabled(action: SyncAction) = when (action) {
        SyncAction.Auto -> canAuto
        SyncAction.Undo -> canAdjust && canUndo
        SyncAction.Close -> true
        else -> canAdjust
    }
    val actions = remember(hasAuto) { SyncAction.entries.filter { hasAuto || it != SyncAction.Auto } }
    LaunchedEffect(kind, timingScope, canAdjust) {
        stopHold()
        val action = focusMemory?.last(kind, timingScope) ?: SyncAction.Earlier
        requesters.getValue(action.takeIf { it in actions && enabled(it) } ?: if (canAdjust) SyncAction.Earlier else SyncAction.Close).focusWhenPlaced()
    }
    val horizontal = (if (tv) 96 else if (phone) 16 else 24).dp * scale
    val space = (if (tv) 16 else 12).dp * scale
    val minTarget = (if (tv) 64 else if (phone) 44 else 48).dp * scale
    val titleSize = (if (tv) 28 else 18).sp * scale
    val statusSize = (if (tv) 22 else 14).sp * scale
    BoxWithConstraints(modifier.fillMaxSize().closesOnBack(dismissOnKeyUp = true) { stopHold(); latestClose() }, contentAlignment = if (phone) Alignment.BottomCenter else Alignment.BottomEnd) {
        Box(Modifier.matchParentSize().dismissScrim { stopHold(); latestClose() })
        val bottom = (if (tv) 180 else if (phone) 16 else 100).dp * scale
        val compact = phone && maxHeight < 460.dp
        val panelHeight = if (compact) (maxHeight / 2 - bottom - 8.dp).coerceAtLeast(0.dp)
            else (maxHeight - bottom - 16.dp * scale).coerceAtLeast(0.dp)
        val availableWidth = if (phone) 360.dp else if (tv) 640.dp * scale else 360.dp
        val padding = (if (tv) 32 else if (phone) 16 else 20).dp * scale
        var announced by remember { mutableStateOf(status) }
        LaunchedEffect(status, holding, applying) {
            if (!holding && !applying) { frameDelay(160L); announced = status }
        }
        fun nav(modifier: Modifier, action: SyncAction): Modifier = modifier.focusRequester(requesters.getValue(action))
            .focusProperties {
                val ordered = actions.filter(::enabled)
                val index = ordered.indexOf(action)
                next = requesters.getValue(ordered[(index + 1).mod(ordered.size)])
                previous = requesters.getValue(ordered[(index - 1).mod(ordered.size)])

            }.onFocusLook { focused ->
                if (focused) latestFocused(action) else { stopHold(); discreteKey = null }
            }.onPreviewKeyEvent { event ->
                val navigation = when {
                    event.key == Key.DirectionDown && (action == SyncAction.Earlier || action == SyncAction.Later) ->
                        if (action == SyncAction.Earlier && canAuto) SyncAction.Auto else SyncAction.Reset
                    event.key == Key.DirectionDown && action == SyncAction.Close -> SyncAction.Earlier
                    event.key == Key.DirectionUp && (action == SyncAction.Earlier || action == SyncAction.Later) -> SyncAction.Close
                    event.key == Key.DirectionUp && action != SyncAction.Close -> if (action == SyncAction.Auto) SyncAction.Earlier else SyncAction.Later
                    event.key in setOf(Key.DirectionLeft, Key.DirectionRight) && action in setOf(SyncAction.Auto, SyncAction.Reset, SyncAction.Undo) -> {
                        val row = actions.filter { it in setOf(SyncAction.Auto, SyncAction.Reset, SyncAction.Undo) && enabled(it) }
                        row.getOrNull(row.indexOf(action) + if (event.key == Key.DirectionLeft) -1 else 1)
                    }
                    else -> null
                }
                val step = when {
                    action != SyncAction.Earlier && action != SyncAction.Later -> 0
                    event.key == Key.DirectionLeft || event.key == Key.Minus -> -1
                    event.key == Key.DirectionRight || event.key == Key.Plus || event.key == Key.Equals -> 1
                    event.key in syncActivationKeys -> if (action == SyncAction.Earlier) -1 else 1
                    else -> 0
                }
                when {
                    tv && navigation != null -> {
                        if (event.type == KeyEventType.KeyDown) {
                            stopHold()
                            requesters.getValue(navigation).requestFocus()
                        }
                        true
                    }
                    step != 0 -> {
                        if (event.type == KeyEventType.KeyDown && direction != event.key) { startHold(step); direction = event.key }
                        else if (event.type == KeyEventType.KeyUp && direction == event.key) stopHold()
                        true
                    }
                    event.key in syncActivationKeys -> {
                        if (event.type == KeyEventType.KeyDown && discreteKey == null) { discreteKey = event.key; act(action) }
                        if (event.type == KeyEventType.KeyUp) discreteKey = null
                        true
                    }
                    else -> false
                }
            }
        Column(Modifier.padding(start = horizontal, end = horizontal, bottom = bottom).widthIn(max = availableWidth).fillMaxWidth()
            .heightIn(max = panelHeight).subtitleObstacle().focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
            .clip(RoundedCornerShape(16.dp * scale)).background(Palette.surface.copy(alpha = .97f))
            .pointerInput(Unit) { detectTapGestures { } }.semantics { paneTitle = syncTitle(kind) }
            .padding(horizontal = padding, vertical = if (compact) 2.dp else padding), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else space)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).then(if (compact && failed) Modifier.pointerClickable(role = Role.Button, onClick = {
                    if (hasAuto) offsets.subtitles.retry() else offsets.retryAudio()
                }) else Modifier)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(syncTitle(kind), Modifier.weight(1f), fontSize = titleSize, fontWeight = FontWeight.SemiBold, color = Palette.text,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (compact && !hasSignedStatus) Text("Applied: ${offsetLabel(value)}", fontSize = 12.sp,
                            color = Palette.text, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
                    }
                    if (compact) Text(status,
                        Modifier.clearAndSetSemantics { liveRegion = LiveRegionMode.Polite; contentDescription = announced },
                        fontSize = 13.sp, lineHeight = 16.sp, color = if (failed) Palette.danger else Palette.secondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(fontFeatureSettings = "tnum"))
                }
                val closeShape = minTarget / 2
                val closeLook = if (tv) Modifier.onFocusLook { closeFocused = it }
                    .tvFocusOutline(closeFocused, closeShape, scale) else Modifier
                AccessibleIconButton(Lucide.X, "Close ${syncTitle(kind).lowercase()}", latestClose,
                    modifier = nav(Modifier.size(minTarget), SyncAction.Close).then(closeLook),
                    iconSize = (if (tv) 26 else 18).dp * scale,
                    tint = if (tv && closeFocused) Palette.background else Palette.text,
                    wash = Palette.text.takeIf { tv && closeFocused })
            }
            if (!compact) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                Text(status, Modifier.clearAndSetSemantics { liveRegion = LiveRegionMode.Polite; contentDescription = announced },
                    color = if (failed) Palette.danger else Palette.text, fontSize = statusSize, fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"))
                if (!hasSignedStatus) {
                    Text("Applied: ${offsetLabel(value)}", fontSize = statusSize, color = Palette.secondary, style = TextStyle(fontFeatureSettings = "tnum"))
                }
                if (hasAuto && subtitle.manual) Text("Auto paused", fontSize = statusSize, color = Palette.secondary)
                if (hasAuto && autoReason != null) Text(autoReason, fontSize = statusSize, color = Palette.secondary)
                if (experimental) Text(EXPERIMENTAL_SUBTITLE_SYNC, fontSize = statusSize, color = Palette.secondary)
                Text("100 ms per press · Hold to adjust faster", fontSize = (if (tv) 18 else 12).sp * scale, color = Palette.secondary)
                if (failed) SyncButton("Try again", minTarget, statusSize.value, { if (hasAuto) offsets.subtitles.retry() else offsets.retryAudio() })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(space)) {
                listOf(SyncAction.Earlier, SyncAction.Later).forEach { action ->
                    val sign = if (action == SyncAction.Earlier) -1 else 1
                    SyncButton(action.name, minTarget, statusSize.value, { act(action) }, nav(Modifier.weight(1f), action), tv, scale,
                        enabled = canAdjust, step = { startHold(sign) }, stop = { stopHold() }, kind = action,
                        description = "${if (hasAuto) "Subtitles" else "Audio"} ${action.name.lowercase()} by 100 ms")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(space)) {
                actions.filter { it == SyncAction.Auto || it == SyncAction.Reset || it == SyncAction.Undo }.forEach { action ->
                    SyncButton(action.name, minTarget, statusSize.value, { act(action) }, nav(Modifier.weight(1f), action), tv, scale,
                        enabled = enabled(action))
                }
            }
            if (compact) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text("100 ms per press · Hold to adjust faster", fontSize = 11.sp, lineHeight = 12.sp, color = Palette.secondary)
                    val extra = listOfNotNull("Auto paused".takeIf { hasAuto && subtitle.manual }, EXPERIMENTAL_SUBTITLE_SYNC.takeIf { experimental }, autoReason)
                    if (extra.isNotEmpty()) Text(extra.joinToString(" · "), fontSize = 11.sp, lineHeight = 12.sp, color = Palette.secondary)
                }
            }
        }
    }
}

@Composable
private fun SyncButton(label: String, minimum: androidx.compose.ui.unit.Dp, textSize: Float, click: () -> Unit,
    modifier: Modifier = Modifier, tv: Boolean = false, scale: Float = 1f, enabled: Boolean = true,
    step: (() -> Unit)? = null, stop: (() -> Unit)? = null, kind: SyncAction? = null, description: String? = null) {
    var focused by remember { mutableStateOf(false) }
    val latestClick by rememberUpdatedState(click)
    val latestStep by rememberUpdatedState(step)
    val latestStop by rememberUpdatedState(stop)
    val shape = RoundedCornerShape(12.dp * scale)
    val pointer = if (!enabled || step == null) Modifier.pointerClickable(enabled = enabled, role = Role.Button, shape = shape, onClick = click)
    else Modifier.getsFocusBack().focusable(enabled).semantics { role = Role.Button; contentDescription = description ?: label; onClick { latestClick(); true } }
        .pointerInput(Unit) { detectTapGestures(onPress = {
            latestStep?.invoke()
            try { tryAwaitRelease() } finally { latestStop?.invoke() }
        }) }
    val ink = if (tv && focused) Palette.background else if (enabled) Palette.text else Palette.tertiary
    Row(modifier.heightIn(min = minimum).onFocusLook { focused = it }.then(
        if (tv) Modifier.tvFocusOutline(focused, 12.dp * scale, scale) else Modifier.insetFocusOutline(focused, 12.dp * scale, width = 2.dp))
        .clip(shape).background(if (tv && focused) Palette.text else Palette.raised).then(pointer)
        .padding(horizontal = 8.dp * scale, vertical = 4.dp * scale), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        if (kind != null) {
            Icon(if (kind == SyncAction.Earlier) Lucide.Minus else Lucide.Plus, null, Modifier.size(16.dp * scale), ink)
            Spacer(Modifier.width(6.dp * scale))
        }
        Text(label, if (description == null) Modifier else Modifier.clearAndSetSemantics { }, color = ink,
            fontSize = textSize.sp, fontWeight = FontWeight.Medium)
    }
}
