package org.viptv.app.features.remote

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.LocalPlatformContext
import com.composables.icons.lucide.*
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.Button
import org.viptv.app.components.ClampedText
import org.viptv.app.components.CoversScreen
import org.viptv.app.components.IconButton
import org.viptv.app.components.TextButton
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.frameDelay
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerHoldable
import org.viptv.app.components.readsInFull
import org.viptv.app.features.settings.BusyRing
import org.viptv.app.features.settings.VizioSetupEngine
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.features.settings.rememberVizioSetupEngine
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.VizioRemoteAction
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
    onMoveDevice: (from: VizioTv, to: VizioTv) -> Boolean = { _, _ -> false },
    setupEngine: VizioSetupEngine? = null,
    engineFactory: (() -> VizioRemoteEngine?)? = null,
) {
    val context = LocalPlatformContext.current
    val resolvedSetup = setupEngine ?: if (engineFactory == null) rememberVizioSetupEngine() else null
    val moveDevice by rememberUpdatedState(onMoveDevice)
    val controller = remember(context, scope, tv.origin, receiverUrl, resolvedSetup) {
        TvRemoteController(engineFactory ?: ({ vizioRemoteEngine(context, tv.origin) }), scope, receiverUrl,
            relocate = resolvedSetup?.let { setup -> suspend { setup.relocate(tv) { found -> moveDevice(tv, found) } } })
    }
    DisposableEffect(controller) {
        controller.open()
        onDispose { controller.close() }
    }
    val online = controller.online
    LaunchedEffect(tv.origin, resolvedSetup, online) {
        if (!online) return@LaunchedEffect
        val found = runCatching { resolvedSetup?.refresh(tv) }.getOrNull()
        if (found != null && found != tv) onUpdateDevice(found)
    }
    var pickerOpen by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<VizioTv?>(null) }
    var moreOpen by remember { mutableStateOf(false) }
    CoversScreen()
    RemoteKeepScreenOn(true)
    RemoteHardwareVolume(controller.online, controller::volumeUp, controller::volumeDown)
    Box(Modifier.fillMaxSize().background(Palette.background).closesOnBack(close = onClose)
        .pointerClickable(interactionSource = null, indication = null) {}) {
        RemotePage(tv, controller, swipeMode, onClose,
            onDevices = { pickerOpen = true }, onMore = { moreOpen = true }, onPairAgain = { onPairAgain(tv) })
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
            setupEngine = resolvedSetup,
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
private fun RemotePage(
    tv: VizioTv,
    controller: TvRemoteController,
    swipeMode: Boolean,
    onClose: () -> Unit,
    onDevices: () -> Unit,
    onMore: () -> Unit,
    onPairAgain: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val send: (VizioRemoteKey) -> Unit = { key ->
        if (controller.key(key)) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit = { key, action ->
        if (controller.key(key, action) && action != VizioRemoteAction.KEYUP) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    var playing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Palette.background).navigationBarsPadding()
        .padding(horizontal = 18.dp).padding(top = 10.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        RemoteHeader(tv, controller, onDevices, onClose)
        if (controller.online || controller.checking) {
            RemoteOpenCard(controller)
            RemoteAppsRow(controller, tv.chipset)
            RemoteKeyRow(controller, onMore, playing, sendAction, onPlay = {
                playing = !playing
                send(if (playing) VizioRemoteKey.PAUSE else VizioRemoteKey.PLAY)
            })
            if (swipeMode) {
                RemoteSwipePad(send, Modifier.weight(1f).fillMaxWidth())
            } else {
                RemoteDpad(sendAction, Modifier.weight(1f).fillMaxWidth())
            }
            RemoteBottomRow(send, sendAction)
            controller.appNotice?.let { RemoteNotice(it, controller::dismissAppNotice) }
        } else {
            RemoteOfflineCard(tv.name, controller.looking, controller::retry, onPairAgain, onMore)
        }
    }
}

@Composable
private fun RemoteHeader(tv: VizioTv, controller: TvRemoteController, onDevices: () -> Unit, dismiss: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ dismiss() }, Modifier.size(40.dp)) {
            Icon(Lucide.ArrowLeft, "Close remote", Modifier.size(22.dp), tint = Palette.text)
        }
        Column(Modifier.weight(1f).onFocusChanged { focused = it.hasFocus }.pointerClickable(onClickLabel = "Choose TV") { onDevices() }
            .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ClampedText(tv.name, Modifier.weight(1f, fill = false).readsInFull(focused), maxLines = 1,
                    fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                Icon(Lucide.ChevronRight, null, Modifier.size(20.dp), tint = Palette.secondary)
            }
            Text(tv.model ?: "Vizio TV", color = Palette.secondary, fontSize = 13.sp)
        }
        Column(Modifier.pointerClickable(onClickLabel = "Turn off") { controller.powerOff() }
            .padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(Lucide.Power, "Turn off", Modifier.size(26.dp), tint = Palette.text)
            Text("Turn off", color = Palette.secondary, fontSize = 10.sp)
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
private fun RemoteAppsRow(controller: TvRemoteController, chipset: String?) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (app in remoteApps) {
            Column(Modifier.width(64.dp).clip(RoundedCornerShape(14.dp))
                .pointerClickable(onClickLabel = "Open ${app.label}") { controller.launchApp(app, chipset) }
                .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(Palette.raised), contentAlignment = Alignment.Center) {
                    val icon = app.icon
                    if (icon != null) {
                        Image(painterResource(icon), app.label, Modifier.size(56.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop)
                    } else {
                        Text(app.label, color = Palette.text, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center, maxLines = 2)
                    }
                }
                Text(app.label, color = Palette.secondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Modifier.remoteHoldKey(
    label: String,
    key: VizioRemoteKey,
    send: (VizioRemoteKey, VizioRemoteAction) -> Unit,
    shape: Shape = CircleShape,
): Modifier = pointerHoldable(
    onClickLabel = label,
    shape = shape,
    onHoldStart = { send(key, VizioRemoteAction.KEYDOWN) },
    onHoldEnd = { send(key, VizioRemoteAction.KEYUP) },
) { send(key, VizioRemoteAction.KEYPRESS) }

@Composable
private fun RemoteKeyRow(controller: TvRemoteController, onMore: () -> Unit, playing: Boolean,
    sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        RemoteRoundAction(Lucide.MonitorPlay, "Input") { controller.openInputs() }
        RemoteRoundHoldAction(Lucide.Menu, "Menu", VizioRemoteKey.MENU, sendAction)
        RemoteRoundHoldAction(Lucide.House, "Home", VizioRemoteKey.HOME, sendAction)
        RemoteRoundAction(if (playing) Lucide.Pause else Lucide.Play, if (playing) "Pause" else "Play", onClick = onPlay)
        RemoteRoundAction(Lucide.Ellipsis, "More", onClick = onMore)
    }
}

@Composable
private fun RemoteRoundHoldAction(
    icon: ImageVector,
    label: String,
    key: VizioRemoteKey,
    sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit,
) {
    Column(Modifier.clip(RoundedCornerShape(16.dp)).remoteHoldKey(label, key, sendAction, RoundedCornerShape(16.dp))
        .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(54.dp).clip(CircleShape).background(Palette.raised), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(24.dp), tint = Palette.text)
        }
        Text(label, color = Palette.secondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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
private fun RemoteDpad(sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit, modifier: Modifier) {
    Box(modifier.heightIn(min = 280.dp).clip(RemotePadShape).background(Palette.surface)) {
        RemoteDirection(Lucide.ArrowUp, "Up", VizioRemoteKey.UP, sendAction, Modifier.align(Alignment.TopCenter).padding(top = 18.dp))
        RemoteDirection(Lucide.ArrowDown, "Down", VizioRemoteKey.DOWN, sendAction, Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp))
        RemoteDirection(Lucide.ArrowLeft, "Left", VizioRemoteKey.LEFT, sendAction, Modifier.align(Alignment.CenterStart).padding(start = 18.dp))
        RemoteDirection(Lucide.ArrowRight, "Right", VizioRemoteKey.RIGHT, sendAction, Modifier.align(Alignment.CenterEnd).padding(end = 18.dp))
        Box(Modifier.size(96.dp).align(Alignment.Center).clip(CircleShape).background(Palette.raised)
            .remoteHoldKey("OK", VizioRemoteKey.OK, sendAction),
            contentAlignment = Alignment.Center) {
            Text("OK", color = Palette.text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun RemoteDirection(icon: ImageVector, label: String, key: VizioRemoteKey, sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit, modifier: Modifier) {
    Box(modifier.size(78.dp).clip(CircleShape)
        .remoteHoldKey(label, key, sendAction),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(32.dp), tint = Palette.text)
    }
}

@Composable
private fun RemoteSwipePad(send: (VizioRemoteKey) -> Unit, modifier: Modifier) {
    val density = LocalDensity.current
    val threshold = with(density) { remoteSwipeThresholdDp.dp.toPx() }
    var drag by remember { mutableStateOf(Offset.Zero) }
    Box(modifier.heightIn(min = 280.dp).clip(RemotePadShape).background(Palette.surface)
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
private fun RemoteBottomRow(send: (VizioRemoteKey) -> Unit, sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        RemoteCircleHoldKey(Lucide.ArrowLeft, "Back", VizioRemoteKey.BACK, sendAction)
        RemoteCircleKey(Lucide.VolumeX, "Mute", VizioRemoteKey.MUTE_TOGGLE, send)
        Row(Modifier.weight(1f).height(56.dp).clip(CircleShape).background(Palette.raised)) {
            Box(Modifier.weight(1f).fillMaxHeight()
                .remoteHoldKey("Volume down", VizioRemoteKey.VOL_DOWN, sendAction),
                contentAlignment = Alignment.Center) { Icon(Lucide.Minus, "Volume down", Modifier.size(22.dp), tint = Palette.text) }
            Box(Modifier.width(50.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Icon(Lucide.Volume2, null, Modifier.size(22.dp), tint = Palette.tertiary)
            }
            Box(Modifier.weight(1f).fillMaxHeight()
                .remoteHoldKey("Volume up", VizioRemoteKey.VOL_UP, sendAction),
                contentAlignment = Alignment.Center) { Icon(Lucide.Plus, "Volume up", Modifier.size(22.dp), tint = Palette.text) }
        }
    }
}

@Composable
private fun RemoteCircleHoldKey(icon: ImageVector, label: String, key: VizioRemoteKey, sendAction: (VizioRemoteKey, VizioRemoteAction) -> Unit) {
    Box(Modifier.size(56.dp).clip(CircleShape).background(Palette.raised)
        .remoteHoldKey(label, key, sendAction),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(23.dp), tint = Palette.text)
    }
}

@Composable
private fun RemoteCircleKey(icon: ImageVector, label: String, key: VizioRemoteKey, send: (VizioRemoteKey) -> Unit) {
    Box(Modifier.size(56.dp).clip(CircleShape).background(Palette.raised)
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
    Box(Modifier.fillMaxSize().background(RemoteScrim).closesOnBack(close = onClose).pointerClickable { onClose() }, contentAlignment = Alignment.BottomCenter) {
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
    Box(Modifier.fillMaxSize().background(RemoteScrim).closesOnBack(close = controller::closeInputs).pointerClickable { controller.closeInputs() }, contentAlignment = Alignment.BottomCenter) {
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
private fun RemoteOfflineCard(tvName: String, looking: Boolean, retry: () -> Unit, pairAgain: () -> Unit, more: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.raised).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (looking) BusyRing(20.dp, 2.dp)
            Text(if (looking) "Looking for $tvName…" else "Can't reach $tvName", color = Palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Text(if (looking) "It didn't answer at its last address. Checking your Wi-Fi for it."
            else "Turn the TV on and check it's on the same Wi-Fi as this phone.", color = Palette.secondary, fontSize = 14.sp)
        TextButton(retry, enabled = !looking, contentPadding = PaddingValues(0.dp)) {
            Text("Try again", color = if (looking) Palette.tertiary else Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        TextButton(pairAgain, contentPadding = PaddingValues(0.dp)) { Text("Pair again", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        TextButton(more, contentPadding = PaddingValues(0.dp)) { Text("More controls", color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    }
}
