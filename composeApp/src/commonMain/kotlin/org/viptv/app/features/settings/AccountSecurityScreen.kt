package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Lucide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.connection.*
import org.viptv.app.state.ALLOW_NEW_ACCOUNTS_TARGET
import org.viptv.app.state.allowNewAccountsOffNote
import org.viptv.app.state.allowNewAccountsOnNote
import org.viptv.app.state.allowNewAccountsUnread
import org.viptv.app.theme.Palette

internal const val accountSecurityTitle = "Account & security"
internal const val accountSecurityLead = "Your name, username and the ways you sign in. Nothing here changes your profiles."
internal const val usernameNote = "You sign in with this."
internal const val passkeyOnlyPasswordNote = "Passkey-only sign-in is on."
internal const val newRecoveryCodeTitle = "Make a new recovery code?"
internal const val newRecoveryCodeBody = "Your current recovery code stops working as soon as the new one is made. The new code is shown only once."
internal const val newRecoveryCodeFailed = "Could not make a new recovery code. Your current code still works."
private const val recoveryNote = "Resets your password if you can't sign in."

internal class AccountSecurityActions(
    val saveName: suspend (String) -> AccountIdentity,
    val saveUsername: suspend (String) -> AccountIdentity,
    val makeRecoveryCode: suspend () -> RecoveryKit,
    val stepUp: suspend (String, String?) -> Unit,
    val unlockHousehold: suspend (String) -> Unit,
    val nameSaved: (AccountIdentity) -> Unit,
    val usernameSaved: (AccountIdentity) -> Unit,
    val recoveryCodeMade: (RecoveryKit) -> Unit,
    val changePassword: () -> Unit,
    val passkeyStepUp: (suspend () -> Unit)? = null,
    val openPasskeys: () -> Unit = {},
)

internal fun accountSecurityNote(identity: AccountIdentity?): String? = identity?.let { "${it.name} · @${it.username}" }

internal fun recoveryCodeNote(generatedAt: Long?, dayLabel: (Long) -> String): String =
    generatedAt?.let { "Made ${dayLabel(it * 1000L).let { day -> if (day == "Today" || day == "Yesterday") day.lowercase() else day }}. $recoveryNote" }
        ?: recoveryNote

private enum class AccountEditor { Name, Username }

@Composable
internal fun AccountSecurityScreen(identity: AccountIdentity?, busy: Boolean, error: String?, load: () -> Unit,
    actions: AccountSecurityActions?, compact: Boolean = false, layout: SettingsLayout = if (compact) SettingsLayout.Phone else SettingsLayout.Desktop,
    passkeys: PasskeySettingsModel? = null, confirmations: AccountConfirmations = remember { AccountConfirmations() },
    allowNewAccounts: Boolean? = null,
    loadAllowNewAccounts: (() -> Unit)? = null, setAllowNewAccounts: ((Boolean) -> Unit)? = null,
    twoFactor: TwoFactorState? = null, allowNewAccountsFailed: Boolean = false, allowNewAccountsAsked: Boolean = false) {
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(passkeys) { passkeys?.load(); passkeys?.returnFromRecovery(made = true) }
    val shouldLoadAllowNewAccounts = loadAllowNewAccounts != null
    LaunchedEffect(shouldLoadAllowNewAccounts) { if (shouldLoadAllowNewAccounts) loadAllowNewAccounts?.invoke() }
    LaunchedEffect(twoFactor) { twoFactor?.load() }
    val setup = twoFactor?.setup
    if (twoFactor != null && setup != null) {
        TwoFactorSetupPage(twoFactor, setup, compact)
        if (actions != null) AccountConfirmationDialogs(confirmations, twoFactor.enabled ?: (identity?.security?.totpEnabled == true),
            identity?.security?.passwordLogin == false, identity?.security?.passkeys ?: 0, actions)
        return
    }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<AccountEditor?>(null) }
    var confirmingRecovery by remember { mutableStateOf(false) }
    var makingRecovery by remember { mutableStateOf(false) }
    var recoveryFailure by remember { mutableStateOf<String?>(null) }
    val security = identity?.security
    val passkeySecurity = passkeys?.security
    val passkeyOnly = passkeySecurity?.let { !it.passwordLogin } ?: (security?.passwordLogin == false)
    val passkeyCount = passkeySecurity?.passkeys?.size ?: security?.passkeys ?: 0
    val stepUpBlocked = passkeyOnly && (actions?.passkeyStepUp == null || passkeyCount == 0)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!compact) SettingsPaneTitle(accountSecurityTitle)
        Text(accountSecurityLead, color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp)
        if (identity != null) {
            AccountGroup("Identity", layout) {
                AccountRow("Display name", identity.name, action = actions?.let { { editing = AccountEditor.Name } })
                AccountDivider()
                AccountRow("Username", "@${identity.username}", note = if (stepUpBlocked) passkeyStepUpElsewhere else usernameNote,
                    action = actions?.takeUnless { stepUpBlocked }?.let { { editing = AccountEditor.Username } })
                AccountDivider()
                AccountRow("Role", if (identity.role == "owner") "Owner" else "Member")
            }
            AccountGroup("Sign-in", layout) {
                AccountRow("Password", if (passkeyOnly) "Off" else "On", note = if (passkeyOnly) passkeyOnlyPasswordNote else null,
                    action = actions?.takeUnless { passkeyOnly }?.changePassword)
                if (passkeys != null && !passkeys.unsupported) {
                    AccountDivider()
                    AccountRow("Passkeys", if (passkeySecurity == null) null else if (passkeyCount == 0) "None" else "$passkeyCount",
                        note = PasskeyCopy.rowNote, action = actions?.openPasskeys)
                    if (passkeySecurity != null) {
                        AccountDivider()
                        PasskeyOnlyRow(passkeys)
                    }
                }
            }
            if (twoFactor != null && twoFactor.available) {
                val totpOn = twoFactor.enabled ?: security?.totpEnabled
                AccountGroup("Two-factor authentication", layout) {
                    AccountRow("Authenticator app", totpOn?.let { if (it) "On" else "Off" }, note = twoFactorNote(totpOn), pending = twoFactor.busy || twoFactor.loading && totpOn == null,
                        action = actions?.takeIf { totpOn != null && !twoFactor.busy }?.let { { twoFactor.open() } })
                }
                twoFactor.error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.danger) }
                if (twoFactor.loadFailed && totpOn == null) TextButton(twoFactor::load) { Text("Retry") }
            }
            AccountGroup("Recovery", layout) {
                AccountRow("Recovery code", when (security?.recoveryCodeSet) { true -> "Saved"; false -> "Not set"; null -> null },
                    note = if (stepUpBlocked) passkeyStepUpElsewhere else recoveryCodeNote(security?.recoveryGeneratedAt, ::historyDayLabel),
                    pending = makingRecovery,
                    action = actions?.takeUnless { stepUpBlocked }?.let { { if (!makingRecovery) { recoveryFailure = null; confirmingRecovery = true } } })
            }
            recoveryFailure?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.danger) }
            if (identity.role == "owner" && (allowNewAccounts != null || allowNewAccountsFailed)) {
                Column(Modifier.revealedOnFailure(ALLOW_NEW_ACCOUNTS_TARGET), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountGroup("Server", layout) {
                        if (allowNewAccounts != null) AllowNewAccountsRow(allowNewAccounts, setAllowNewAccounts)
                        else AccountRow("Allow new accounts", LOAD_RETRY.takeUnless { allowNewAccountsAsked },
                            note = if (allowNewAccountsAsked) "Loading…" else allowNewAccountsUnread, pending = allowNewAccountsAsked,
                            actionLabel = LOAD_RETRY, action = loadAllowNewAccounts.takeUnless { allowNewAccountsAsked })
                    }
                    MutationFailure(ALLOW_NEW_ACCOUNTS_TARGET)
                }
            }
        } else Text(if (busy) "Loading your account…" else "Could not load your account.", color = Palette.secondary)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = Palette.danger) }
        if (identity == null || error != null) TextButton({ load(); loadAllowNewAccounts?.invoke() }, enabled = !busy) { Text("Retry account") }
    }
    if (identity == null || actions == null) return
    when (editing) {
        AccountEditor.Name -> DisplayNameEditor(identity.name, compact, confirmations, actions.saveName,
            saved = { editing = null; actions.nameSaved(it) }, cancel = { editing = null })
        AccountEditor.Username -> UsernameEditor(identity.username, compact, confirmations, actions.saveUsername,
            saved = { editing = null; actions.usernameSaved(it) }, cancel = { editing = null })
        null -> Unit
    }
    val cancelRecovery: () -> Unit = { confirmingRecovery = false; passkeys?.returnFromRecovery() }
    if (confirmingRecovery) InputAlertDialog(onDismissRequest = cancelRecovery, containerColor = Palette.surface,
        modifier = Modifier.widthIn(max = 460.dp),
        title = { Text(newRecoveryCodeTitle) }, text = { Text(newRecoveryCodeBody) },
        confirmButton = { TextButton({
            confirmingRecovery = false
            if (!makingRecovery) {
                makingRecovery = true
                scope.launch {
                    try { actions.recoveryCodeMade(confirmations.run("Make a new recovery code") { actions.makeRecoveryCode() }) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: AccountConfirmationCancelled) { passkeys?.returnFromRecovery() }
                    catch (_: Exception) { recoveryFailure = newRecoveryCodeFailed; passkeys?.returnFromRecovery() }
                    finally { makingRecovery = false }
                }
            }
        }) { Text("Make new code") } },
        dismissButton = { TextButton(cancelRecovery) { Text("Cancel") } })
    passkeys?.let { model -> PasskeyDialogs(model, makeRecoveryCode = { recoveryFailure = null; confirmingRecovery = true }.takeUnless { stepUpBlocked }) }
    twoFactor?.let { TwoFactorTurnOffDialog(it) }
    AccountConfirmationDialogs(confirmations, twoFactor?.enabled ?: (security?.totpEnabled == true), passkeyOnly, passkeyCount, actions)
}

@Composable
private fun AccountGroup(label: String, layout: SettingsLayout, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        SettingsGroupLabel(label, layout)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Palette.surface) { Column(content = content) }
    }
}

@Composable
private fun AccountDivider() { HorizontalDivider(color = Palette.raised, thickness = 1.dp) }

@Composable
private fun AccountRow(label: String, value: String?, note: String? = null, pending: Boolean = false, actionLabel: String? = null,
    action: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (action != null) Modifier.pointerClickable(onClickLabel = actionLabel, onClick = action) else Modifier)
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
            note?.let { Text(it, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = Palette.secondary) }
        }
        if (pending) MutationSpinner(16.dp)
        value?.let { Text(it, Modifier.widthIn(max = 200.dp), fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (action != null) Icon(Lucide.ChevronRight, null, Modifier.size(17.dp), tint = Palette.tertiary)
    }
}

@Composable
private fun AllowNewAccountsRow(checked: Boolean, onToggle: ((Boolean) -> Unit)?) {
    val note = if (checked) allowNewAccountsOnNote else allowNewAccountsOffNote
    val toggle = if (onToggle != null) Modifier.pointerToggleable(checked, enabled = true, role = Role.Switch, onValueChange = onToggle) else Modifier
    Row(Modifier.fillMaxWidth().then(toggle)
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp)
        .semantics(mergeDescendants = true) { stateDescription = if (checked) "On" else "Off" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Allow new accounts", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(note, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = Palette.secondary)
        }
        Switch(checked, null, enabled = onToggle != null,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent, checkedThumbColor = Palette.background))
    }
}
