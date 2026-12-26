package org.viptv.app.features.settings

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.viptv.app.components.BackControl
import org.viptv.app.components.Button
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.TextButton
import org.viptv.app.components.loadingRow
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.connection.epochMillis
import org.viptv.app.format.is24HourTime
import org.viptv.app.state.*
import org.viptv.app.theme.Palette

internal class DeviceCommands(
    val rename: (String, String) -> Unit = { _, _ -> },
    val signOut: (String) -> Unit = {},
    val signOutOthers: () -> Unit = {},
    val signOutAll: () -> Unit = {},
)

internal sealed interface DeviceDialog {
    data class More(val id: String) : DeviceDialog
    data class Rename(val id: String) : DeviceDialog
    data class SignOut(val id: String) : DeviceDialog
    data object SignOutOthers : DeviceDialog
    data object SignOutAll : DeviceDialog
}

@Composable
internal fun rememberDeviceClock(): Long {
    val now by produceState(epochMillis()) { while (true) { delay(30_000); value = epochMillis() } }
    return now
}

@Composable
internal fun AccountDevicesScreen(snapshot: AccountDevices?, busy: Boolean, error: String?, load: () -> Unit,
    commands: DeviceCommands, compact: Boolean = false, back: (() -> Unit)? = null,
    retryable: Boolean = true) {
    var dialog by remember { mutableStateOf<DeviceDialog?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val returns = remember { mutableMapOf<String, FocusRequester>() }
    var returnTo by remember { mutableStateOf<String?>(null) }
    val mutations = LocalPendingMutation.current
    val now = rememberDeviceClock()
    val clock24 = remember { is24HourTime() }
    val groups = snapshot?.groups()
    val permissions = snapshot?.permissions()
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(snapshot) {
        val open = dialog
        val id = when (open) { is DeviceDialog.More -> open.id; is DeviceDialog.Rename -> open.id; is DeviceDialog.SignOut -> open.id; else -> null }
        val device = id?.let { key -> snapshot?.devices?.firstOrNull { it.id == key } }
        val gone = when (open) {
            null -> false
            is DeviceDialog.Rename -> device == null || permissions?.rename?.invoke(device) != true
            is DeviceDialog.More -> device == null
            is DeviceDialog.SignOut -> device == null || permissions?.signOut?.invoke(device) != true
            DeviceDialog.SignOutOthers -> permissions?.signOutOthers != true
            DeviceDialog.SignOutAll -> snapshot == null || permissions?.signOutAll != true
        }
        if (gone) {
            if (open is DeviceDialog.Rename) mutations.failure(MutationTarget(MutationKind.Account, renameDeviceTarget(open.id)))?.let { notice = it }
            dialog = null
        }
    }
    LaunchedEffect(dialog, snapshot) {
        val target = returnTo ?: return@LaunchedEffect
        if (dialog != null) return@LaunchedEffect
        val order = listOfNotNull(groups?.current) + groups?.others.orEmpty()
        val index = order.indexOfFirst { it.id == target }
        val landing = if (index >= 0) order[index] else groups?.others?.firstOrNull() ?: groups?.current
        returnTo = null
        landing?.let { device -> runCatching { returns[device.id]?.requestFocus() } }
    }
    fun open(next: DeviceDialog, row: String?) { notice = null; row?.let { returnTo = it }; dialog = next }
    val horizontal = settingsPaneHorizontalPadding(compact, fallback = if (compact) 16.dp else 0.dp)
    val vertical = settingsPaneVerticalPadding(compact, fallback = 0.dp)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = horizontal, vertical = vertical)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (compact) {
                    Box(Modifier.fillMaxWidth().height(56.dp)) {
                        back?.let { BackControl(it, Modifier.align(Alignment.CenterStart)) }
                        Text("Devices & sessions", Modifier.align(Alignment.Center), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (back != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BackControl(back, desktop = true)
                        SettingsPaneTitle("Devices & sessions")
                    }
                } else {
                    SettingsPaneTitle("Devices & sessions")
                }
                Text(devicesLead(snapshot), fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)
            }
        }
        val loading = busy && snapshot == null
        if (loading || groups?.current != null) {
            item { DeviceGroupLabel("This device", compact) }
            item {
                DeviceCard(compact) {
                    if (loading) DeviceSkeletonRow(compact, Modifier.semantics { contentDescription = "Loading devices" })
                    else groups?.current?.let { device ->
                        AccountDeviceRow(device, now, clock24, compact, returns.getOrPut(device.id) { FocusRequester() },
                            rename = if (permissions?.rename?.invoke(device) == true) ({ open(DeviceDialog.Rename(device.id), device.id) }) else null,
                            signOut = null, more = { open(DeviceDialog.More(device.id), device.id) })
                    }
                }
            }
        }
        if (loading || snapshot != null) item { DeviceGroupLabel("Other devices", compact) }
        if (loading) item { DeviceCard(compact) { repeat(3) { index -> if (index > 0) DeviceHairline(); DeviceSkeletonRow(compact) } } }
        else if (snapshot != null && groups?.others.isNullOrEmpty()) item {
            Text("No other devices are signed in.", Modifier.padding(vertical = 8.dp), color = Palette.secondary, fontSize = 14.sp)
        } else if (groups != null) item {
            DeviceCard(compact) {
                groups.others.forEachIndexed { index, device ->
                    if (index > 0) DeviceHairline()
                    AccountDeviceRow(device, now, clock24, compact, returns.getOrPut(device.id) { FocusRequester() },
                        rename = if (permissions?.rename?.invoke(device) == true) ({ open(DeviceDialog.Rename(device.id), device.id) }) else null,
                        signOut = if (permissions?.signOut?.invoke(device) == true) ({ open(DeviceDialog.SignOut(device.id), device.id) }) else null,
                        more = { open(DeviceDialog.More(device.id), device.id) })
                }
            }
        }
        if (permissions?.restricted == true) item {
            Text(DEVICES_RESTRICTED_NOTE, Modifier.padding(top = 14.dp), color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp)
        }
        if (permissions?.signOutOthers == true || permissions?.signOutAll == true) item {
            Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (permissions.signOutOthers) {
                    if (compact) DeviceCard(true) { DangerTextRow("Sign out all other devices", busy) { open(DeviceDialog.SignOutOthers, null) } }
                    else DeviceInlineAction("Sign out all other devices", danger = true, enabled = !busy) { open(DeviceDialog.SignOutOthers, null) }
                }
                if (permissions.signOutAll) Button({ open(DeviceDialog.SignOutAll, null) }, Modifier.widthIn(min = 240.dp).height(40.dp),
                    enabled = !busy, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.danger.copy(alpha = .12f), contentColor = Palette.danger)) {
                    Text("Sign out of all devices", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            Column(Modifier.padding(top = 14.dp)) {
                (notice ?: error)?.let { Text(it, color = Palette.danger, fontSize = 14.sp, lineHeight = 20.sp) }
                if (retryable && (error != null || snapshot == null && !busy)) TextButton(load, enabled = !busy) { Text("Retry") }
                if (snapshot != null) TextButton({ notice = null; load() }, enabled = !busy) { Text("Refresh") }
            }
        }
    }
    val devices = snapshot?.devices.orEmpty()
    when (val open = dialog) {
        null -> Unit
        is DeviceDialog.More -> devices.firstOrNull { it.id == open.id }?.let { device ->
            DeviceMoreSheet(device, now, clock24,
                rename = if (permissions?.rename?.invoke(device) == true) ({ dialog = DeviceDialog.Rename(device.id) }) else null,
                signOut = if (permissions?.signOut?.invoke(device) == true) ({ dialog = DeviceDialog.SignOut(device.id) }) else null,
                dismiss = { dialog = null })
        }
        is DeviceDialog.Rename -> devices.firstOrNull { it.id == open.id }?.let { device ->
            val target = MutationTarget(MutationKind.Account, renameDeviceTarget(device.id))
            RenameDeviceDialog(device.displayName(), compact, mutations.isPending(target), mutations.failure(target),
                save = { commands.rename(device.id, it) }, dismiss = { dialog = null })
        }
        is DeviceDialog.SignOut -> devices.firstOrNull { it.id == open.id }?.let { device ->
            val target = MutationTarget(MutationKind.Account, signOutDeviceTarget(device.id))
            AccountDeviceConfirmation(DeviceSignOut.One(device.displayName()), mutations.failure(target),
                { dialog = null }, { commands.signOut(device.id) }, pending = mutations.isPending(target))
        }
        DeviceDialog.SignOutOthers -> {
            val target = MutationTarget(MutationKind.Account, SIGN_OUT_OTHERS_TARGET)
            AccountDeviceConfirmation(DeviceSignOut.Others, mutations.failure(target),
                { dialog = null }, commands.signOutOthers, pending = mutations.isPending(target))
        }
        DeviceDialog.SignOutAll -> {
            val target = MutationTarget(MutationKind.Account, SIGN_OUT_ALL_TARGET)
            AccountDeviceConfirmation(DeviceSignOut.All, mutations.failure(target) ?: error,
                { dialog = null }, commands.signOutAll, pending = mutations.isPending(target) || busy)
        }
    }
}

@Composable
private fun DeviceGroupLabel(text: String, compact: Boolean) {
    Text(text.uppercase(), Modifier.padding(top = if (compact) 18.dp else 24.dp, bottom = 8.dp, start = if (compact) 4.dp else 0.dp)
        .semantics { heading() }, color = Palette.tertiary, fontSize = if (compact) 11.sp else 12.sp,
        letterSpacing = if (compact) .88.sp else .72.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun DeviceCard(compact: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.text.copy(alpha = if (compact) .06f else .05f)),
        content = content)
}

@Composable
private fun DeviceHairline() = HorizontalDivider(color = Palette.text.copy(alpha = .08f))

@Composable
private fun DeviceSkeletonRow(compact: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.loadingRow().fillMaxWidth().heightIn(min = if (compact) 72.dp else 68.dp).padding(horizontal = 16.dp, vertical = if (compact) 12.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(40.dp).background(Palette.text.copy(alpha = .08f), RoundedCornerShape(10.dp)))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.width(140.dp).height(14.dp).background(Palette.text.copy(alpha = .08f), RoundedCornerShape(4.dp)))
            Box(Modifier.width(220.dp).height(10.dp).background(Palette.text.copy(alpha = .06f), RoundedCornerShape(4.dp)))
        }
    }
}

@Composable
private fun DangerTextRow(label: String, busy: Boolean, click: () -> Unit) {
    TextButton(click, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !busy, shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 16.dp)) {
        Text(label, Modifier.fillMaxWidth(), color = Palette.danger, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}
