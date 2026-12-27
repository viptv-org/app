package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.FormFailure
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.AppTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.viptv.app.components.Button
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.pageRow
import org.viptv.app.state.GATEWAY_CHECK_ACTION
import org.viptv.app.state.GATEWAY_DELETE_ACTION
import org.viptv.app.state.GATEWAY_ENABLE_ACTION
import org.viptv.app.state.GATEWAY_SHARE_ACTION
import org.viptv.app.state.gatewayGrantTarget
import org.viptv.app.state.gatewayTarget
import org.viptv.app.components.TextButton
import org.viptv.app.components.Switch
import org.viptv.app.connection.*
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.rememberFormSave
import org.viptv.app.theme.Palette

@Composable
internal fun GatewaySettings(snapshot: GatewaySnapshot?, checks: Map<String, GatewayCheck>, grants: Map<String, List<Long>>,
    busy: Boolean, error: String?, errorCode: String?, loadError: String?, remote: RemoteConnection?,
    refresh: () -> Unit, check: (String) -> Unit, setEnabled: (String, Boolean) -> Unit, remove: (String) -> Unit,
    grantAccess: (String, Long, () -> Unit) -> Unit, revokeAccess: (String, Long) -> Unit, loadGrants: (String) -> Unit,
    television: Boolean = false, scale: Float = 1f, first: FocusRequester? = null, left: FocusRequester? = null,
    canManage: Boolean = true, readOnlyNote: String? = null, canShare: Boolean = false,
    share: (String, Boolean) -> Unit = { _, _ -> }) {
    if (television) {
        TvGatewaySettings(snapshot, checks, busy, error, errorCode, loadError, refresh, check, setEnabled, scale, first, left,
            if (canManage) null else readOnlyNote)
        return
    }
    var registering by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<Gateway?>(null) }
    var deleting by remember { mutableStateOf<Gateway?>(null) }
    var deleted by remember { mutableStateOf<String?>(null) }
    val deletedCard = rememberFailureReveal(deleted?.let { gatewayTarget(it, GATEWAY_DELETE_ACTION) })
    var granting by remember { mutableStateOf<Gateway?>(null) }
    var unsharing by remember { mutableStateOf<Gateway?>(null) }
    val secretStorageConfigured = snapshot?.secret_storage_configured != false
    val failure = loadError.takeUnless { busy }
    BoxWithConstraints {
        val compact = maxWidth < 640.dp
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (compact) TextButton(refresh, enabled = !busy) { Text("Refresh") }
            else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                SettingsPaneTitle("Playback gateways")
                TextButton(refresh, enabled = !busy) { Text("Refresh") }
            }
        Text("Gateways transcode and deliver streams this device cannot play directly. Gateways are shared across the account.", color = Palette.secondary)
        if (!secretStorageConfigured) Text("The server's encryption keyring is not configured, so no gateway can be registered until the operator configures it.", color = Palette.danger)
        failure?.let {
            Text(it, color = Palette.danger)
            TextButton(refresh) { Text("Retry") }
        }
        val operationMessage = gatewayCodeMessage(errorCode) ?: error
        operationMessage?.let { Text(it, color = Palette.danger) }
        if (failure == null) settingsGateMessage(canManage, readOnlyNote, null)?.let { Text(it.text, color = Palette.secondary) }
        if (canManage) Button({ registering = true }, enabled = secretStorageConfigured && !busy) { Text("Register gateway") }
        if (snapshot == null && busy) ListRowSkeleton(rows = 2, gap = 12.dp,
            card = SkeletonCard(14.dp, PaddingValues(16.dp), height = if (compact) 346.dp else 258.dp, alignment = Alignment.Top))
        snapshot?.items.orEmpty().forEach { gateway ->
            GatewayCard(gateway, checks[gateway.id], busy,
                { check(gateway.id) }, { setEnabled(gateway.id, it) },
                { replacing = gateway }, { deleting = gateway }, { granting = gateway },
                share = if (canShare && gateway.can_manage) ({ on -> if (on) share(gateway.id, true) else unsharing = gateway }) else null,
                actions = if (gateway.id == deleted) Modifier.bringIntoViewRequester(deletedCard) else Modifier)
        }
        if (snapshot != null && snapshot.items.isEmpty() && failure == null) Text("No gateways are configured for your account.", color = Palette.secondary)
        }
    }
    if (registering) {
        val remoteConnection = remote
        if (remoteConnection != null) GatewayForm(null, remoteConnection, canShare,
            dismiss = { registering = false }, saved = { registering = false; refresh() }) else registering = false
    }
    replacing?.let { target ->
        val remoteConnection = remote
        if (remoteConnection != null) GatewayForm(target, remoteConnection, canShare && target.can_manage,
            dismiss = { replacing = null }, saved = { replacing = null; refresh() })
    }
    unsharing?.let { target -> InputAlertDialog(onDismissRequest = { unsharing = null }, containerColor = Palette.surface,
        title = { Text("Stop sharing ${target.name}?") },
        text = { Text("Accounts without their own access lose this gateway at their next playback.") },
        confirmButton = { DangerConfirmButton("Stop sharing", onClick = { share(target.id, false); unsharing = null }) },
        dismissButton = { TextButton({ unsharing = null }) { Text("Cancel") } }) }
    deleting?.let { target -> InputAlertDialog(onDismissRequest = { deleting = null }, containerColor = Palette.surface,
        title = { Text("Delete ${target.name}?") },
        text = { Text("Playback that uses this gateway will stop until another gateway is configured or shared with your account.") },
        confirmButton = { DangerConfirmButton("Delete", onClick = { deleted = target.id; remove(target.id); deleting = null }, enabled = !busy) },
        dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } }) }
    granting?.let { opened ->
        val target = snapshot?.items?.find { it.id == opened.id } ?: opened
        GatewayAccessDialog(target, grants[target.id], busy, error, errorCode,
            { loadGrants(target.id) }, { id, saved -> grantAccess(target.id, id, saved) }, { revokeAccess(target.id, it) },
            { granting = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayCard(gateway: Gateway, checked: GatewayCheck?, busy: Boolean,
    check: () -> Unit, setEnabled: (Boolean) -> Unit, replace: () -> Unit, remove: () -> Unit, grants: () -> Unit,
    share: ((Boolean) -> Unit)? = null, actions: Modifier = Modifier) {
    val mutations = LocalPendingMutation.current
    val sharing = mutations.isPending(gatewayTarget(gateway.id, GATEWAY_SHARE_ACTION))
    val enabling = mutations.isPending(gatewayTarget(gateway.id, GATEWAY_ENABLE_ACTION))
    val deleting = mutations.isPending(gatewayTarget(gateway.id, GATEWAY_DELETE_ACTION))
    val checking = mutations.isPending(gatewayTarget(gateway.id, GATEWAY_CHECK_ACTION))
    Surface(Modifier.pageRow(), color = Palette.surface, shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.revealedOnFailure(gatewayTarget(gateway.id, GATEWAY_ENABLE_ACTION)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(gateway.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(gateway.accessLine(), fontSize = 13.sp, color = Palette.secondary)
                    }
                    if (enabling) MutationSpinner(20.dp, color = Palette.secondary)
                    else if (gateway.can_manage) Switch(gateway.enabled, setEnabled, enabled = !busy, modifier = Modifier)
                }
                MutationFailure(gatewayTarget(gateway.id, GATEWAY_ENABLE_ACTION))
            }
            Text(gateway.endpoint, fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Namespace ${gateway.namespace} · priority ${gateway.priority} · ${if (gateway.enabled) "Enabled" else "Disabled"}", fontSize = 13.sp, color = Palette.secondary)
            checked?.let { Text(capacityLabel(it), fontSize = 13.sp, color = if (it.ready) Palette.body else Palette.secondary) }
            share?.let { change ->
                Column(Modifier.revealedOnFailure(gatewayTarget(gateway.id, GATEWAY_SHARE_ACTION)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GatewayShareSwitch(gateway.share_with_all_accounts, sharing, enabled = !busy && !sharing, change = change)
                    MutationFailure(gatewayTarget(gateway.id, GATEWAY_SHARE_ACTION))
                }
            }
            Column(actions.revealedOnFailure(gatewayTarget(gateway.id, GATEWAY_CHECK_ACTION)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Button(check, enabled = !busy && !checking) {
                        if (checking) { MutationSpinner(16.dp, color = Palette.background); Spacer(Modifier.width(8.dp)); Text("Checking…") }
                        else Text(if (checked == null) "Check capacity" else "Check again")
                    }
                    if (gateway.can_manage) {
                        TextButton(replace, enabled = !busy) { Text("Replace") }
                        DangerConfirmButton("Delete", remove, enabled = !busy, pending = deleting, pendingLabel = "Deleting…")
                        TextButton(grants, enabled = !busy) { Text("Access", color = Palette.secondary) }
                    }
                }
                MutationFailure(gatewayTarget(gateway.id, GATEWAY_CHECK_ACTION))
                MutationFailure(gatewayTarget(gateway.id, GATEWAY_DELETE_ACTION))
            }
        }
    }
}

@Composable
private fun GatewayShareSwitch(shared: Boolean, pending: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Share with all server accounts", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("Every account on this server can play through this gateway. They can't see its key or change it.",
                fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
        }
        if (pending) MutationSpinner(16.dp, color = Palette.secondary)
        Switch(shared, change, enabled = enabled)
    }
}

@Composable
private fun GatewayAccessDialog(gateway: Gateway, grantees: List<Long>?, busy: Boolean, error: String?, errorCode: String?,
    load: () -> Unit, grant: (Long, () -> Unit) -> Unit, revoke: (Long) -> Unit, dismiss: () -> Unit) {
    var accountInput by remember { mutableStateOf("") }
    var revoking by remember { mutableStateOf<Long?>(null) }
    val mutations = LocalPendingMutation.current
    LaunchedEffect(gateway.id) { load() }
    InputAlertDialog(onDismissRequest = { if (!busy) dismiss() }, containerColor = Palette.surface, textScrolls = true,
        title = { Text("Access to ${gateway.name}") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
            Text("Grant access to another account ID. Revoked accounts lose this gateway at their next playback.", color = Palette.secondary)
            if (gateway.share_with_all_accounts) Text("Every account on this server can already use this gateway. Accounts granted here keep access if you stop sharing.",
                color = Palette.secondary)
            (gatewayCodeMessage(errorCode) ?: error)?.let { message ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(message, Modifier.weight(1f, fill = false), color = Palette.danger)
                    if (grantees == null) TextButton(load, enabled = !busy) { Text("Retry") }
                }
            }
            if (grantees == null && busy) ListRowSkeleton(rows = 1)
            val ids = grantees ?: emptyList()
            if (ids.isEmpty() && grantees != null) Text("No account has access yet.", color = Palette.secondary)
            ids.forEach { id ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Account $id", Modifier.weight(1f), fontSize = 14.sp, color = Palette.text)
                    val revokingTarget = gatewayTarget(gateway.id, gatewayGrantTarget(id))
                    if (mutations.isPending(revokingTarget)) MutationSpinner(16.dp, color = Palette.danger)
                    else DangerConfirmButton("Revoke", { revoking = id }, enabled = !busy)
                }
                MutationFailure(gatewayTarget(gateway.id, gatewayGrantTarget(id)))
            }
            val grantId = accountInput.toLongOrNull()
            val form = rememberFormSave(gatewayTarget(gateway.id, gatewayGrantTarget(grantId ?: 0)))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppTextField(accountInput, { accountInput = it }, Modifier.weight(1f), enabled = !busy && !form.pending,
                    label = "Account ID", onEscape = { if (!busy) dismiss() },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Button({ form.sent(); grantId?.let { id -> grant(id) { accountInput = "" } } },
                    enabled = !busy && grantId != null && !form.pending) { FormSaveLabel(form.pending, "Grant", "Granting…") }
            }
            FormFailure(form.failure)
        } },
        confirmButton = { TextButton(dismiss, enabled = !busy) { Text("Close") } })
    revoking?.let { id -> InputAlertDialog(onDismissRequest = { if (!busy) revoking = null }, containerColor = Palette.surface,
        title = { Text("Revoke access?") },
        text = { Text("Account $id will lose access to ${gateway.name}.") },
        confirmButton = { DangerConfirmButton("Revoke", onClick = { revoke(id); revoking = null }, enabled = !busy) },
        dismissButton = { TextButton({ revoking = null }, enabled = !busy) { Text("Cancel") } }) }
}

internal fun capacityLabel(check: GatewayCheck): String = when {
    !check.ready -> "Not ready"
    check.available == null -> "Capacity unknown"
    else -> "Ready · ${check.available.inputs} inputs, ${check.available.outputs} outputs, ${check.available.viewers} viewers"
}

@Composable
private fun GatewayForm(existing: Gateway?, remote: RemoteConnection, canShare: Boolean, dismiss: () -> Unit, saved: () -> Unit) {
    SecureWindow(dialog = true)
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var endpoint by remember { mutableStateOf(existing?.endpoint.orEmpty()) }
    var namespace by remember { mutableStateOf(existing?.namespace.orEmpty()) }
    var priority by remember { mutableStateOf(existing?.priority?.toString().orEmpty()) }
    var key by remember { mutableStateOf("") }
    var shared by remember { mutableStateOf(existing?.share_with_all_accounts == true) }
    var submitting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val priorityValid = priority.isBlank() || priority.toIntOrNull() in 0..10000
    val valid = name.isNotBlank() && endpoint.isNotBlank() && namespace.isNotBlank() && key.isNotBlank() && priorityValid
    fun submit() {
        if (submitting || !valid) return
        submitting = true; failure = null
        scope.launch {
            try {
                val parsed = priority.toIntOrNull()
                val sharing = shared.takeIf { canShare }
                if (existing == null) remote.registerGateway(name, endpoint, namespace, parsed, key, sharing)
                else remote.replaceGateway(existing.id, name, endpoint, namespace, parsed, key, sharing)
                saved()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (thrown: RemoteFailure) { failure = gatewayCodeMessage(thrown.code) ?: thrown.message }
            catch (_: Exception) { failure = "Could not save the gateway. Try again." }
            finally { submitting = false }
        }
    }
    InputAlertDialog(onDismissRequest = { if (!submitting) dismiss() }, containerColor = Palette.surface, textScrolls = true,
        title = { Text(if (existing == null) "Register gateway" else "Replace ${existing.name}") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
            AppTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !submitting, label = "Name", onEscape = { if (!submitting) dismiss() })
            AppTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), enabled = !submitting, label = "HTTPS endpoint", onEscape = { if (!submitting) dismiss() },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            AppTextField(namespace, { namespace = it }, Modifier.fillMaxWidth(), enabled = !submitting, label = "Namespace", onEscape = { if (!submitting) dismiss() })
            AppTextField(priority, { priority = it }, Modifier.fillMaxWidth(), enabled = !submitting, label = "Priority (0–10000)", onEscape = { if (!submitting) dismiss() },
                isError = !priorityValid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            if (!priorityValid) Text("Use a priority from 0 to 10000.", color = Palette.danger, fontSize = 13.sp)
            AppTextField(key, { key = it }, Modifier.fillMaxWidth(), enabled = !submitting, label = "Integration key", onEscape = { if (!submitting) dismiss() },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
            if (canShare) GatewayShareSwitch(shared, pending = false, enabled = !submitting) { shared = it }
            FormFailure(failure)
            if (submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = { TextButton(::submit, enabled = valid && !submitting) { Text(if (existing == null) "Register" else "Replace") } },
        dismissButton = { TextButton(dismiss, enabled = !submitting) { Text("Cancel") } })
}
