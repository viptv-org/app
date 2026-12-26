package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.TvAction
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.retryState
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.loadingRow
import org.viptv.app.components.readsInFull
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.connection.cleanDeviceName
import org.viptv.app.format.is24HourTime
import org.viptv.app.state.*
import org.viptv.app.theme.Palette

private val TvRowFill = Color(0xFF191919)

@Composable
internal fun TvAccountDevices(snapshot: AccountDevices?, busy: Boolean, error: String?, load: () -> Unit,
    scale: Float, first: FocusRequester, sidebar: FocusRequester, back: () -> Unit, retryable: Boolean = true,
    commands: DeviceCommands = DeviceCommands()) {
    var dialog by remember { mutableStateOf<DeviceDialog?>(null) }
    var returnTo by remember { mutableStateOf<String?>(null) }
    var order by remember { mutableStateOf(emptyList<String>()) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val mutations = LocalPendingMutation.current
    val now = rememberDeviceClock()
    val clock24 = remember { is24HourTime() }
    val groups = snapshot?.groups()
    val permissions = snapshot?.permissions()
    val rows = listOfNotNull(groups?.current) + groups?.others.orEmpty()
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(snapshot) {
        val open = dialog
        val id = when (open) { is DeviceDialog.More -> open.id; is DeviceDialog.Rename -> open.id; is DeviceDialog.SignOut -> open.id; else -> null }
        val gone = when (open) {
            null, DeviceDialog.SignOutAll -> false
            DeviceDialog.SignOutOthers -> permissions?.signOutOthers != true
            else -> rows.none { it.id == id }
        }
        if (gone) dialog = null
    }
    LaunchedEffect(dialog, snapshot) {
        if (dialog != null) { order = rows.map { it.id }; return@LaunchedEffect }
        val target = returnTo ?: return@LaunchedEffect
        returnTo = null
        val present = rows.map { it.id }
        val landing = if (target in present) target else {
            val index = order.indexOf(target)
            order.drop(index + 1).firstOrNull { it in present } ?: order.take(maxOf(index, 0)).lastOrNull { it in present }
                ?: groups?.current?.id
        }
        withFrameNanos { }
        landing?.let { runCatching { requesters[it]?.requestFocus() } }
    }
    fun requester(device: AccountDevice) = if (device.current || groups?.current == null && device == rows.firstOrNull()) first
        else requesters.getOrPut(device.id) { FocusRequester() }
    groups?.current?.let { requesters[it.id] = first }
    val standIn = rememberTvStandIn(retryState(error != null || snapshot == null, busy)) { first.claim() }
    Column(Modifier.fillMaxSize().closesOnBack(close = back), verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
        TvSettingsHeading("Devices & sessions", scale, subtitle = devicesLead(snapshot))
        val loading = busy && snapshot == null
        if (loading || groups?.current != null) TvDeviceGroupLabel("This device", scale)
        if (loading) TvDeviceSkeleton(scale)
        groups?.current?.let { device ->
            TvAccountDeviceRow(device, now, clock24, scale, requester(device), sidebar,
                enabled = permissions?.rename?.invoke(device) == true) { returnTo = device.id; dialog = DeviceDialog.More(device.id) }
        }
        if (loading || snapshot != null) TvDeviceGroupLabel("Other devices", scale)
        if (loading) repeat(3) { TvDeviceSkeleton(scale) }
        if (snapshot != null && groups?.others.isNullOrEmpty()) Text("No other devices are signed in.",
            Modifier.padding(vertical = 12.dp * scale), color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
        groups?.others?.forEach { device ->
            val actionable = permissions?.rename?.invoke(device) == true || permissions?.signOut?.invoke(device) == true
            TvAccountDeviceRow(device, now, clock24, scale, requester(device), sidebar, enabled = actionable) {
                returnTo = device.id; dialog = DeviceDialog.More(device.id)
            }
        }
        if (permissions?.restricted == true) Text(DEVICES_RESTRICTED_NOTE, Modifier.padding(vertical = 8.dp * scale),
            color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        if (permissions?.signOutOthers == true) {
            Spacer(Modifier.height(8.dp * scale))
            val others = remember { FocusRequester() }
            TvAction(Modifier.fillMaxWidth().heightIn(min = 80.dp * scale), scale, ring = false, left = sidebar, requester = others,
                background = TvRowFill, cornerRadius = 14.dp * scale, enabled = !busy, keepFocus = true,
                contentPadding = PaddingValues(horizontal = 28.dp * scale), arrangement = Arrangement.Start,
                activate = { dialog = DeviceDialog.SignOutOthers }) {
                Text("Sign out all other devices", color = tvSurfaceInk().danger,
                    fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (error != null) Text(error, Modifier.padding(top = 4.dp * scale), color = Palette.danger,
            fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        if (retryable && (error != null || snapshot == null && !busy) || standIn.waiting) {
            TvAction(standIn.watch().fillMaxWidth().heightIn(min = 96.dp * scale), scale, ring = false, left = sidebar,
                requester = if (rows.isEmpty()) first else null, activate = { if (!busy) load() }) { tint ->
                Text(if (standIn.waiting) "Loading…" else "Retry", color = tint, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    when (val open = dialog) {
        null -> Unit
        is DeviceDialog.More -> rows.firstOrNull { it.id == open.id }?.let { device ->
            TvDevicePanel(device, now, clock24, scale,
                rename = if (permissions?.rename?.invoke(device) == true) ({ dialog = DeviceDialog.Rename(device.id) }) else null,
                signOut = if (permissions?.signOut?.invoke(device) == true) ({ dialog = DeviceDialog.SignOut(device.id) }) else null,
                dismiss = { dialog = null })
        }
        is DeviceDialog.Rename -> rows.firstOrNull { it.id == open.id }?.let { device ->
            val target = MutationTarget(MutationKind.Account, renameDeviceTarget(device.id))
            TvRenameDeviceDialog(device.displayName(), scale, mutations.isPending(target), mutations.failure(target),
                save = { commands.rename(device.id, it) }, dismiss = { dialog = null })
        }
        is DeviceDialog.SignOut -> rows.firstOrNull { it.id == open.id }?.let { device ->
            val target = MutationTarget(MutationKind.Account, signOutDeviceTarget(device.id))
            TvDeviceSignOutDialog(DeviceSignOut.One(device.displayName()), scale, mutations.isPending(target), mutations.failure(target),
                confirm = { commands.signOut(device.id) }, dismiss = { dialog = null })
        }
        DeviceDialog.SignOutOthers -> {
            val target = MutationTarget(MutationKind.Account, SIGN_OUT_OTHERS_TARGET)
            TvDeviceSignOutDialog(DeviceSignOut.Others, scale, mutations.isPending(target), mutations.failure(target),
                confirm = commands.signOutOthers, dismiss = { dialog = null })
        }
        DeviceDialog.SignOutAll -> Unit
    }
}

@Composable
private fun TvDeviceGroupLabel(text: String, scale: Float) {
    Text(text.uppercase(), Modifier.padding(top = 16.dp * scale, bottom = 4.dp * scale).semantics { heading() },
        color = Palette.tertiary, fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp, letterSpacing = (1.4f * scale).sp,
        fontWeight = FontWeight.Bold)
}

@Composable
private fun TvDeviceSkeleton(scale: Float) {
    Box(Modifier.loadingRow().fillMaxWidth().height(120.dp * scale).background(TvRowFill, RoundedCornerShape(14.dp * scale)))
}

@Composable
private fun TvAccountDeviceRow(device: AccountDevice, now: Long, clock24: Boolean, scale: Float, requester: FocusRequester,
    left: FocusRequester, enabled: Boolean, open: () -> Unit) {
    var rowFocused by remember { mutableStateOf(false) }
    TvAction(Modifier.fillMaxWidth().heightIn(min = 120.dp * scale), scale, ring = false, left = left, requester = requester,
        background = TvRowFill, cornerRadius = 14.dp * scale, keepFocus = true, enabled = true, onFocusedChanged = { rowFocused = it },
        contentPadding = PaddingValues(horizontal = 28.dp * scale), arrangement = Arrangement.Start,
        activate = { if (enabled) open() }) { ink ->
        val surface = tvSurfaceInk()
        val focused = surface.onLight
        DeviceIconTile(device, 40.dp * scale, ink, ink.copy(alpha = .1f))
        Spacer(Modifier.width(20.dp * scale))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
            Text(device.displayName(), Modifier.readsInFull(rowFocused), color = ink, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = surface.secondary
            Text(device.platformLine(), Modifier.readsInFull(rowFocused), color = detail, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(device.activityLine(now, clock24).joinToString(" · "), Modifier.readsInFull(rowFocused), color = detail, fontSize = (20 * scale).sp,
                lineHeight = (26 * scale).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TvDevicePanel(device: AccountDevice, now: Long, clock24: Boolean, scale: Float, rename: (() -> Unit)?,
    signOut: (() -> Unit)?, dismiss: () -> Unit) {
    val renameStop = rememberTvDialogStop()
    val signOutStop = rememberTvDialogStop()
    val cancelStop = rememberTvDialogStop()
    val stops = listOfNotNull(renameStop.takeIf { rename != null }, signOutStop.takeIf { signOut != null }, cancelStop)
    TvDialogPanel(scale, device.displayName(), stops, stops.first(), dismiss, actions = {
        rename?.let { TvDialogAction(scale, "Rename", renameStop, activate = it) }
        signOut?.let { TvDialogAction(scale, "Sign out", signOutStop, danger = true, activate = it) }
        TvDialogAction(scale, "Cancel", cancelStop, activate = dismiss)
    }) {
        Text(device.platformLine(), color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
        Text(device.activityLine(now, clock24).joinToString(" · "), color = Palette.secondary, fontSize = (24 * scale).sp,
            lineHeight = (34 * scale).sp)
    }
}

@Composable
private fun TvRenameDeviceDialog(current: String, scale: Float, pending: Boolean, failure: String?, save: (String) -> Unit,
    dismiss: () -> Unit) {
    var typed by remember { mutableStateOf(current) }
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(pending) { if (!pending) submitted = false }
    val locked = pending || submitted
    val trimmed = typed.trim()
    val valid = trimmed.isNotEmpty() && trimmed != current
    val stops = rememberTvDialogStops(3)
    val close = { if (!locked) dismiss() }
    TvDialogPanel(scale, "Rename device", stops, stops[0], close, actions = {
        TvDialogAction(scale, if (locked) "Saving…" else "Save", stops[1], enabled = valid && !locked) {
            if (valid && !submitted && !pending) { submitted = true; save(trimmed) }
        }
        TvDialogAction(scale, "Cancel", stops[2], enabled = !locked) { dismiss() }
    }) {
        TvDialogField("Device name", typed, scale, !locked, stops[0], invalid = failure != null, onEscape = close) { typed = cleanDeviceName(it) }
        Spacer(Modifier.height(12.dp * scale))
        Text("Only shown in your account's device list.", color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        TvFailure(failure, scale)
    }
}

@Composable
private fun TvDeviceSignOutDialog(kind: DeviceSignOut, scale: Float, pending: Boolean, failure: String?, confirm: () -> Unit,
    dismiss: () -> Unit) {
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(pending, failure) { if (!pending) submitted = false }
    val locked = pending || submitted
    val cancel = rememberTvDialogStop()
    val accept = rememberTvDialogStop()
    TvDialogPanel(scale, kind.title, listOf(cancel, accept), cancel, { if (!locked) dismiss() }, actions = {
        TvDialogAction(scale, "Cancel", cancel, enabled = !locked) { dismiss() }
        TvDialogAction(scale, if (locked) "Signing out…" else kind.confirm, accept, enabled = !locked, danger = true, pending = locked) {
            if (!submitted && !pending) { submitted = true; confirm() }
        }
    }) {
        Text(kind.body, color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (36 * scale).sp)
        TvFailure(failure, scale)
    }
}
