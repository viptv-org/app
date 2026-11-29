package org.viptv.app.features.remote

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.LocalPlatformContext
import com.composables.icons.lucide.*
import kotlinx.coroutines.CoroutineScope
import org.viptv.app.components.Button
import org.viptv.app.components.ClampedText
import org.viptv.app.components.IconButton
import org.viptv.app.components.Motion
import org.viptv.app.components.TextButton
import org.viptv.app.components.dismissScrim
import org.viptv.app.components.frameDelay
import org.viptv.app.components.motionSpec
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberOverlayMotion
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.VizioRemoteKey

internal val RemoteOnLight = Color(0xFF111113)
internal val RemoteScrim = Color.Black.copy(alpha = 0.62f)
private val RemoteSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val RemotePadShape = RoundedCornerShape(26.dp)

@Composable
internal fun TvRemoteOverlay(
    tv: VizioTv,
    receiverUrl: String,
    swipeMode: Boolean,
    onSwipeModeChange: (Boolean) -> Unit,
    scope: CoroutineScope,
    onClose: () -> Unit,
    onPairAgain: (VizioTv) -> Unit = {},
    devices: List<VizioTv> = listOf(tv),
    onSelectDevice: (VizioTv) -> Unit = {},
    onForgetDevice: (VizioTv) -> Unit = {},
    onAddDevice: () -> Unit = {},
    onUpdateDevice: (VizioTv) -> Unit = {},
    engineFactory: (() -> VizioRemoteEngine?)? = null,
) {
    val context = LocalPlatformContext.current
    val controller = remember(context, scope, tv, receiverUrl) {
        TvRemoteController(engineFactory ?: ({ vizioRemoteEngine(context, tv.origin) }), scope, receiverUrl)
    }
    DisposableEffect(controller) {
        controller.open()
        onDispose { controller.close() }
    }
    var visible by remember { mutableStateOf(true) }
    var pickerOpen by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<VizioTv?>(null) }
    var moreOpen by remember { mutableStateOf(false) }
    val leave: FiniteAnimationSpec<Float> = motionSpec(tween(Motion.leave, easing = Motion.exit))
    val motion = rememberOverlayMotion(visible,
        containerEnter = motionSpec(tween(Motion.panel, easing = Motion.standard)),
        scrimEnter = motionSpec(tween(Motion.arrive, easing = Motion.standard)),
        leave = leave)
    LaunchedEffect(motion.presented) { if (!motion.presented) onClose() }
    RemoteHardwareVolume(controller.online, controller::volumeUp, controller::volumeDown)
    val dismiss = { visible = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        RemoteKeepScreenOn(motion.presented)
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = motion.scrim }.background(RemoteScrim).dismissScrim { dismiss() })
        RemoteSheet(tv = tv, controller = controller, container = motion.container, enabled = visible,
            swipeMode = swipeMode, dismiss = dismiss, onDevices = { pickerOpen = true },
            onMore = { moreOpen = true }, onPairAgain = { onPairAgain(tv) }, maxWidth = maxWidth)
        if (moreOpen) RemoteMorePanel(controller, swipeMode, onSwipeModeChange,
            onPairAgain = { moreOpen = false; onPairAgain(tv) }, onClose = { moreOpen = false })
        if (controller.inputsOpen) RemoteInputPanel(controller)
        if (pickerOpen) TvDevicePickerPanel(
            devices = devices,
            selectedOrigin = tv.origin,
            onSelect = { pickerOpen = false; onSelectDevice(it) },
            onDetails = { pickerOpen = false; details = it },
            onAdd = { pickerOpen = false; onAddDevice() },
            onRefreshDevice = onUpdateDevice,
            onClose = { pickerOpen = false },
        )
        details?.let { chosen ->
            TvDeviceDetailsPanel(chosen,
                onPairAgain = { details = null; onPairAgain(chosen) },
                onForget = { details = null; onForgetDevice(chosen) },
                onClose = { details = null })
        }
    }
}

@Composable
private fun BoxScope.RemoteSheet(
    tv: VizioTv,
    controller: TvRemoteController,
    container: Float,
    enabled: Boolean,
    swipeMode: Boolean,
    dismiss: () -> Unit,
    onDevices: () -> Unit,
    onMore: () -> Unit,
    onPairAgain: () -> Unit,
    maxWidth: Dp,
) {
    val haptic = LocalHapticFeedback.current
    val send: (VizioRemoteKey) -> Unit = { key ->
        if (enabled && controller.key(key)) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    var playing by remember { mutableStateOf(false) }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .graphicsLayer { translationY = size.height * (1f - container) }
        .clip(RemoteSheetShape)
        .background(Palette.background)
        .navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 18.dp).padding(top = 16.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        RemoteHeader(tv, controller, onDevices, dismiss)
        if (controller.online || controller.checking) {
            RemoteOpenCard(controller)
            RemoteAppsRow(controller)
            RemoteKeyRow(controller, onMore, playing, send, onPlay = {
                playing = !playing
                send(if (playing) VizioRemoteKey.PAUSE else VizioRemoteKey.PLAY)
            })
            if (swipeMode) RemoteSwipePad(send, maxWidth) else RemoteDpad(send)
            RemoteBottomRow(send)
            controller.appNotice?.let { RemoteNotice(it, controller::dismissAppNotice) }
        } else {
            RemoteOfflineCard(tv.name, controller::retry, onPairAgain, onMore)
        }
    }
}

@Composable
private fun RemoteHeader(tv: VizioTv, controller: TvRemoteController, onDevices: () -> Unit, dismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).pointerClickable(onClickLabel = "Choose TV") { onDevices() },
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ClampedText(tv.name, Modifier.weight(1f, fill = false), maxLines = 1,
                    fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                Icon(Lucide.ChevronRight, null, Modifier.size(20.dp), tint = Palette.secondary)
            }
            Text(tv.model ?: "Vizio TV", color = Palette.secondary, fontSize = 13.sp)
        }
        Column(Modifier.pointerClickable(onClickLabel = "Turn off") { controller.powerOff() }
            .padding(horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(Lucide.Power, "Turn off", Modifier.size(26.dp), tint = Palette.text)
            Text("Turn off", color = Palette.secondary, fontSize = 10.sp)
        }
        IconButton({ dismiss() }, Modifier.size(40.dp)) {
            Icon(Lucide.X, "Close remote", Modifier.size(20.dp), tint = Palette.text)
        }
    }
}

@Composable
private fun RemoteOpenCard(controller: TvRemoteController) {
    if (!controller.canLaunch) {
        Text(remoteNoServerMessage, color = Palette.secondary, fontSize = 14.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth())
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.surface)
            .pointerClickable(onClickLabel = "Watch VIPTV on this TV", shape = RoundedCornerShape(18.dp), hover = null) { controller.launchOnTv() }
            .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(42.dp).clip(CircleShape).background(Palette.accent), contentAlignment = Alignment.Center) {
                Icon(Lucide.CirclePlay, null, Modifier.size(24.dp), tint = RemoteOnLight)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (controller.launching) "Opening VIPTV…" else "Watch VIPTV on this TV",
                    color = Palette.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(if (controller.launching) "Check the TV screen" else "Opens the sign-in page in the TV's browser",
                    color = Palette.secondary, fontSize = 12.sp, maxLines = 2)
            }
        }
        controller.launchError?.let { Text(it, color = Palette.secondary, fontSize = 13.sp) }
    }
}

@Composable
private fun RemoteAppsRow(controller: TvRemoteController) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (app in remoteApps) {
            Box(Modifier.size(62.dp).clip(CircleShape).background(Palette.raised)
                .pointerClickable(onClickLabel = "Open ${app.label}", shape = CircleShape, hover = null) { controller.launchApp(app) },
                contentAlignment = Alignment.Center) {
                Text(app.label, color = Palette.text, fontSize = 11.sp, lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2)
            }
        }
    }
}

@Composable
private fun RemoteKeyRow(controller: TvRemoteController, onMore: () -> Unit, playing: Boolean,
    send: (VizioRemoteKey) -> Unit, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        RemoteRoundAction(Lucide.MonitorPlay, "Input") { controller.openInputs() }
        RemoteRoundAction(Lucide.Menu, "Menu") { send(VizioRemoteKey.MENU) }
        RemoteRoundAction(Lucide.House, "Home") { send(VizioRemoteKey.HOME) }
        RemoteRoundAction(if (playing) Lucide.Pause else Lucide.Play, if (playing) "Pause" else "Play", onClick = onPlay)
        RemoteRoundAction(Lucide.Ellipsis, "More", onClick = onMore)
    }
}

@Composable
private fun RemoteRoundAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(16.dp)).pointerClickable(onClickLabel = label) { onClick() }
        .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(54.dp).clip(CircleShape).background(Palette.raised), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(24.dp), tint = Palette.text)
        }
        Text(label, color = Palette.secondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RemoteDpad(send: (VizioRemoteKey) -> Unit) {
    Box(Modifier.fillMaxWidth().height(258.dp).clip(RemotePadShape).background(Palette.surface)) {
        RemoteDirection(Lucide.ArrowUp, "Up", VizioRemoteKey.UP, send, Modifier.align(Alignment.TopCenter).padding(top = 16.dp))
        RemoteDirection(Lucide.ArrowDown, "Down", VizioRemoteKey.DOWN, send, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
        RemoteDirection(Lucide.ArrowLeft, "Left", VizioRemoteKey.LEFT, send, Modifier.align(Alignment.CenterStart).padding(start = 16.dp))
        RemoteDirection(Lucide.ArrowRight, "Right", VizioRemoteKey.RIGHT, send, Modifier.align(Alignment.CenterEnd).padding(end = 16.dp))
        Box(Modifier.size(92.dp).align(Alignment.Center).clip(CircleShape).background(Palette.raised)
            .pointerClickable(onClickLabel = "OK", shape = CircleShape, hover = null) { send(VizioRemoteKey.OK) },
            contentAlignment = Alignment.Center) {
            Text("OK", color = Palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun RemoteDirection(icon: ImageVector, label: String, key: VizioRemoteKey, send: (VizioRemoteKey) -> Unit, modifier: Modifier) {
    Box(modifier.size(74.dp).clip(CircleShape)
        .pointerClickable(onClickLabel = label, shape = CircleShape, hover = null) { send(key) },
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(30.dp), tint = Palette.text)
    }
}

@Composable
private fun RemoteSwipePad(send: (VizioRemoteKey) -> Unit, maxWidth: Dp) {
    val density = LocalDensity.current
    val threshold = with(density) { remoteSwipeThresholdDp.dp.toPx() }
    var drag by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxWidth().height(258.dp).clip(RemotePadShape).background(Palette.surface)
        .pointerClickable(onClickLabel = "OK", shape = RemotePadShape, hover = null) { send(VizioRemoteKey.OK) }
        .pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { drag = Offset.Zero },
                onDrag = { change, amount -> change.consume(); drag += amount },
                onDragEnd = {
                    remoteSwipeKey(drag.x, drag.y, threshold)?.let(send)
                    drag = Offset.Zero
                },
            )
        }, contentAlignment = Alignment.Center) {
        Text("Swipe to move · Tap for OK", color = Palette.tertiary, fontSize = 14.sp)
    }
}

@Composable
private fun RemoteBottomRow(send: (VizioRemoteKey) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        RemoteCircleKey(Lucide.ArrowLeft, "Back", VizioRemoteKey.BACK, send)
        RemoteCircleKey(Lucide.VolumeX, "Mute", VizioRemoteKey.MUTE_TOGGLE, send)
        Row(Modifier.weight(1f).height(54.dp).clip(CircleShape).background(Palette.raised)) {
            Box(Modifier.weight(1f).fillMaxHeight()
                .pointerClickable(onClickLabel = "Volume down", shape = CircleShape, hover = null) { send(VizioRemoteKey.VOL_DOWN) },
                contentAlignment = Alignment.Center) { Icon(Lucide.Minus, "Volume down", Modifier.size(22.dp), tint = Palette.text) }
            Box(Modifier.width(54.dp).fillMaxHeight()
                .pointerClickable(onClickLabel = "Mute", shape = CircleShape, hover = null) { send(VizioRemoteKey.MUTE_TOGGLE) },
                contentAlignment = Alignment.Center) { Icon(Lucide.Volume2, "Mute", Modifier.size(22.dp), tint = Palette.text) }
            Box(Modifier.weight(1f).fillMaxHeight()
                .pointerClickable(onClickLabel = "Volume up", shape = CircleShape, hover = null) { send(VizioRemoteKey.VOL_UP) },
                contentAlignment = Alignment.Center) { Icon(Lucide.Plus, "Volume up", Modifier.size(22.dp), tint = Palette.text) }
        }
    }
}

@Composable
private fun RemoteCircleKey(icon: ImageVector, label: String, key: VizioRemoteKey, send: (VizioRemoteKey) -> Unit) {
    Box(Modifier.size(54.dp).clip(CircleShape).background(Palette.raised)
        .pointerClickable(onClickLabel = label, shape = CircleShape, hover = null) { send(key) },
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(23.dp), tint = Palette.text)
    }
}

@Composable
private fun RemoteNotice(text: String, dismiss: () -> Unit) {
    LaunchedEffect(text) { frameDelay(2_500); dismiss() }
    Text(text, color = Palette.secondary, fontSize = 13.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

@Composable
private fun RemoteMorePanel(
    controller: TvRemoteController,
    swipeMode: Boolean,
    onSwipeModeChange: (Boolean) -> Unit,
    onPairAgain: () -> Unit,
    onClose: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(RemoteScrim).pointerClickable { onClose() }, contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().clip(RemoteSheetShape).background(Palette.background).navigationBarsPadding()
            .pointerClickable {}.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("More controls", color = Palette.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton({ onClose() }, Modifier.size(40.dp)) { Icon(Lucide.X, "Close", Modifier.size(20.dp), tint = Palette.text) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RemoteMoreKey(Lucide.Play, "Play") { controller.key(VizioRemoteKey.PLAY) }
                RemoteMoreKey(Lucide.Pause, "Pause") { controller.key(VizioRemoteKey.PAUSE) }
                RemoteMoreKey(Lucide.Info, "Info") { controller.key(VizioRemoteKey.INFO) }
                RemoteMoreKey(Lucide.Captions, "CC") { controller.key(VizioRemoteKey.CC_TOGGLE) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RemoteMoreKey(Lucide.ArrowDown, "Ch -") { controller.key(VizioRemoteKey.CH_DOWN) }
                RemoteMoreKey(Lucide.ArrowUp, "Ch +") { controller.key(VizioRemoteKey.CH_UP) }
                RemoteMoreKey(Lucide.LogOut, "Exit") { controller.key(VizioRemoteKey.EXIT) }
                RemoteMoreKey(Lucide.Image, "Picture") { controller.key(VizioRemoteKey.PIC_MODE) }
            }
            Row(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp)).background(Palette.surface).padding(4.dp)) {
                RemoteModeSegment("Buttons", !swipeMode) { onSwipeModeChange(false) }
                RemoteModeSegment("Swipe", swipeMode) { onSwipeModeChange(true) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton({ onPairAgain() }, Modifier.weight(1f)) { Text("Pair again", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                Button({ onClose() }, Modifier.weight(1f)) { Text("Done", fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun RowScope.RemoteMoreKey(icon: ImageVector, label: String, action: () -> Unit) {
    Column(Modifier.weight(1f).height(62.dp).clip(RoundedCornerShape(14.dp)).background(Palette.surface)
        .pointerClickable(onClickLabel = label, shape = RoundedCornerShape(14.dp), hover = null) { action() },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, label, Modifier.size(19.dp), tint = Palette.text)
        Text(label, color = Palette.secondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RowScope.RemoteModeSegment(label: String, selected: Boolean, choose: () -> Unit) {
    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(18.dp))
        .background(if (selected) Palette.text else Color.Transparent)
        .pointerClickable(onClickLabel = label) { choose() }, contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) RemoteOnLight else Palette.secondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RemoteInputPanel(controller: TvRemoteController) {
    Box(Modifier.fillMaxSize().background(RemoteScrim).pointerClickable { controller.closeInputs() }, contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().clip(RemoteSheetShape).background(Palette.background).navigationBarsPadding()
            .pointerClickable {}.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("TV input", color = Palette.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (controller.inputBusy) CircularProgressIndicator(Modifier.size(18.dp), color = Palette.secondary, strokeWidth = 2.dp)
                IconButton({ controller.closeInputs() }, Modifier.size(40.dp)) { Icon(Lucide.X, "Close", Modifier.size(20.dp), tint = Palette.text) }
            }
            val inputs = controller.inputList
            when {
                inputs == null && controller.inputBusy -> Text("Reading the TV's inputs…", color = Palette.secondary, fontSize = 14.sp)
                inputs == null -> {
                    controller.inputError?.let { Text(it, color = Palette.secondary, fontSize = 14.sp) }
                    TextButton({ controller.loadInputs() }) { Text("Try again", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                }
                inputs.isEmpty() -> Text("The TV didn't report any inputs.", color = Palette.secondary, fontSize = 14.sp)
                else -> inputs.forEach { input ->
                    val label = input.metaName.ifEmpty { input.name }
                    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(14.dp)).background(Palette.surface)
                        .pointerClickable(onClickLabel = label) { controller.selectInput(input.cname) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            if (input.metaName.isNotEmpty() && input.name.isNotEmpty() && input.name != input.metaName) {
                                Text(input.name, color = Palette.tertiary, fontSize = 12.sp)
                            }
                        }
                        if (input.current) Icon(Lucide.Check, "Current input", Modifier.size(18.dp), tint = Palette.accent)
                    }
                }
            }
            controller.inputError?.takeIf { inputs != null }?.let { Text(it, color = Palette.secondary, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun RemoteOfflineCard(tvName: String, retry: () -> Unit, pairAgain: () -> Unit, more: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.raised).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Can't reach $tvName", color = Palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("Turn the TV on and check it's on the same Wi-Fi as this phone.", color = Palette.secondary, fontSize = 14.sp)
        TextButton(retry, contentPadding = PaddingValues(0.dp)) { Text("Try again", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        TextButton(pairAgain, contentPadding = PaddingValues(0.dp)) { Text("Pair again", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        TextButton(more, contentPadding = PaddingValues(0.dp)) { Text("More controls", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    }
}
