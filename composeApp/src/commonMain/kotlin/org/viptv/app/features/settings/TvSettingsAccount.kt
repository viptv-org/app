package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvReplacedByAnswer
import org.viptv.app.connection.AccountSecurity
import org.viptv.app.state.allowNewAccountsOffNote
import org.viptv.app.state.allowNewAccountsOnNote
import org.viptv.app.state.allowNewAccountsUnread
import org.viptv.app.theme.Palette

internal data class TvAccountInfo(val name: String, val username: String, val role: String, val devices: Int? = null,
    val security: AccountSecurity? = null, val allowNewAccounts: Boolean? = null,
    val allowNewAccountsFailed: Boolean = false, val allowNewAccountsAsked: Boolean = false)

internal const val tvAccountSecurityNote = "Change these from VIPTV on your phone or computer, or in a browser."

private fun onOff(value: Boolean) = if (value) "On" else "Off"

@Composable
internal fun TvSettingsAccount(local: Boolean, info: TvAccountInfo?, scale: Float, initial: FocusRequester,
    sidebar: FocusRequester, leave: () -> Unit, openDashboard: (() -> Unit)?, openDevices: (() -> Unit)? = null,
    busy: Boolean = false, error: String? = null, retry: (() -> Unit)? = null, onReplaced: (Boolean) -> Unit,
    loadAllowNewAccounts: (() -> Unit)? = null) {
    val missing = !local && info == null && retry != null
    val openDevicesOrDashboard = openDevices ?: openDashboard
    val devicesFirst = !local && info != null && openDevicesOrDashboard != null
    val retryFirst = !local && info == null && missing
    val signOutFirst = !devicesFirst && !retryFirst
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(busy, error) { if (!busy) asked = false }
    val retrying = asked && busy
    Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
        TvSettingsHeading("Account", scale)
        if (local) {
            Text("Local mode. Your profiles and progress stay on this TV.",
                fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp, color = Palette.secondary)
        } else if (info != null) {
            TvAccountValue("Display name", info.name, scale)
            TvAccountValue("Username", "@${info.username}", scale)
            TvAccountValue("Role", if (info.role == "owner") "Owner" else "Member", scale)
            info.security?.let { security ->
                TvAccountValue("Password", onOff(security.passwordLogin), scale)
                security.totpEnabled?.let { TvAccountValue("Two-factor authentication", onOff(it), scale) }
                security.passkeys?.let { TvAccountValue("Passkeys", if (it == 0) "None" else "$it", scale) }
                security.recoveryCodeSet?.let { TvAccountValue("Recovery code", if (it) "Saved" else "Not set", scale) }
            }
            if (info.role == "owner") {
                info.allowNewAccounts?.let { enabled ->
                    TvAccountValue("Allow new accounts", onOff(enabled), scale,
                        note = if (enabled) allowNewAccountsOnNote else allowNewAccountsOffNote)
                }
                if (info.allowNewAccounts == null && info.allowNewAccountsFailed && loadAllowNewAccounts != null) TvReplacedByAnswer(onReplaced) {
                    TvSettingsRow("Allow new accounts", subtitle = if (info.allowNewAccountsAsked) "Loading…" else allowNewAccountsUnread,
                        scale = scale, value = LOAD_RETRY, left = sidebar, pending = info.allowNewAccountsAsked, activate = loadAllowNewAccounts)
                }
            }
            Text(tvAccountSecurityNote, Modifier.padding(horizontal = 28.dp * scale, vertical = 8.dp * scale),
                fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary)
            if (openDevicesOrDashboard != null) TvSettingsRow("Devices & sessions", scale = scale,
                value = info.devices?.let { "$it devices" } ?: if (openDevices != null) null else "Manage on the web",
                requester = if (devicesFirst) initial else null, left = sidebar, activate = openDevicesOrDashboard)
        } else {
            Text(if (busy) "Loading account information…" else "Account information is unavailable.",
                fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp, color = Palette.secondary)
        }
        if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp, color = Palette.danger)
        if (!local && retry != null && (missing || error != null || retrying)) TvReplacedByAnswer(onReplaced, 8.dp * scale) {
            TvAction(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale).focusProperties { left = sidebar }, scale, ring = false,
                requester = if (retryFirst) initial else null, enabled = !busy || retrying, keepFocus = true,
                activate = { if (!busy) { asked = true; retry() } }) {
                Text(if (busy) "Loading account…" else "Retry account",
                    fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold, color = it)
            }
            if (missing && openDashboard != null) TvSettingsRow("Open server dashboard", scale = scale, left = sidebar, activate = openDashboard)
        }
        Spacer(Modifier.height(24.dp * scale))
        TvSettingsRow(if (local) "Change connection" else "Sign out", scale = scale,
            requester = if (signOutFirst) initial else null, left = sidebar, activate = leave,
            labelColor = if (local) null else Palette.danger)
    }
}

@Composable
private fun TvAccountValue(label: String, value: String, scale: Float, note: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 96.dp * scale).padding(horizontal = 28.dp * scale, vertical = 12.dp * scale)
        .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
            Text(label, color = Palette.text, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp,
                fontWeight = FontWeight.SemiBold)
            note?.let { Text(it, color = Palette.secondary, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
                fontWeight = FontWeight.Medium) }
        }
        Text(value, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Medium)
    }
}
