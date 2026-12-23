package org.viptv.app.features.settings

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

internal object PasskeyCopy {
    const val rowNote = "Sign in with your face, fingerprint or screen lock."
    const val lead = "A passkey signs you in with your face, fingerprint or screen lock instead of a password. You can add one on each device you use."
    const val empty = "No passkeys yet."
    const val addElsewhere = "Add passkeys from VIPTV in a browser."
    const val loadFailed = "Could not load your passkeys."
    const val added = "Passkey added."
    const val removed = "Passkey removed."
    const val alreadyOnDevice = "This device already has a passkey for your account."
    const val addFailed = "Could not add the passkey. Try again."
    const val renameFailed = "Could not rename the passkey. Try again."
    const val removeFailed = "Could not remove the passkey. Try again."
    const val lastPasskey = "Turn off passkey-only sign-in to remove your last passkey."
    const val removeBody = "You won't be able to sign in with this passkey any more. Remove it from your password manager or device too."
    const val onlyOffNote = "Turn off password sign-in. You'll sign in with a passkey, or your recovery code if you lose them."
    const val onlyOnNote = "Only passkeys and your recovery code can sign in."
    const val addPasskeyFirst = "Add a passkey first."
    const val makeRecoveryFirst = "Make a recovery code first."
    const val turnOnBody = "Your password will be deleted and password sign-in will stop on every device. If you lose all of your passkeys, only your recovery code can get you back in."
    const val makeNewRecoveryCode = "Make a new recovery code"
    const val turnOnFailed = "Could not turn on passkey-only sign-in. Try again."
    const val onlyOn = "Passkey-only sign-in is on."
    const val passwordBackBody = "Choose a new password. You'll be able to sign in with it or with a passkey."
    const val passwordBackFailed = "Could not turn on password sign-in. Try again."
    const val passwordOn = "Password sign-in is on."
    fun limit(max: Int) = "You have $max passkeys, the most an account can have. Remove one to add another."
}

internal class PasskeySettingsModel(
    private val api: PasskeyAccount,
    private val authenticator: PasskeyAuthenticator,
    private val scope: CoroutineScope,
    private val confirmations: AccountConfirmations,
    private val announce: (String) -> Unit = {},
    private val passwordSet: (String) -> Unit = {},
) {
    var security by mutableStateOf<PasskeySecurity?>(null); private set
    var loading by mutableStateOf(false); private set
    var loadFailed by mutableStateOf(false); private set
    var unsupported by mutableStateOf(false); private set
    var pending by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var naming by mutableStateOf<AccountPasskey?>(null); private set
    var renaming by mutableStateOf<AccountPasskey?>(null); private set
    var removing by mutableStateOf<AccountPasskey?>(null); private set
    var turningOn by mutableStateOf(false); private set
    var turningOff by mutableStateOf(false); private set
    var dialogError by mutableStateOf<String?>(null); private set

    val canCreate: Boolean get() = authenticator.available
    val passkeyOnly: Boolean get() = security?.passwordLogin == false
    private val passkeys: List<AccountPasskey> get() = security?.passkeys.orEmpty()
    val atLimit: Boolean get() = security?.let { it.passkeys.size >= it.maxPasskeys } == true

    fun removeBlockedReason(passkey: AccountPasskey): String? = when {
        passkeyOnly && passkeys.size <= 1 && passkeys.any { it.id == passkey.id } -> PasskeyCopy.lastPasskey
        passkeyOnly && !canCreate -> passkeyStepUpElsewhere
        else -> null
    }

    fun switchBlockedReason(): String? {
        val current = security ?: return null
        return when {
            !canCreate -> passkeyStepUpElsewhere
            current.passwordLogin && current.passkeys.isEmpty() -> PasskeyCopy.addPasskeyFirst
            current.passwordLogin && !current.recoveryCodeSet -> PasskeyCopy.makeRecoveryFirst
            else -> null
        }
    }

    fun load() {
        if (loading) return
        loading = true; loadFailed = false
        scope.launch {
            try {
                val next = api.security()
                if (next == null) unsupported = true else security = next
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { loadFailed = true }
            finally { loading = false }
        }
    }

    fun clearNotice() { notice = null; error = null }

    fun add() {
        if (pending != null || !canCreate || atLimit) return
        val name = authenticator.suggestedName()
        launchAction("add", passkeyOnlyStepUp = false, failed = { failure ->
            error = when {
                failure is PasskeyCancelled -> null
                failure is PasskeyAlreadyOnDevice || (failure as? RemoteFailure)?.code == passkeyAlreadyRegisteredCode -> PasskeyCopy.alreadyOnDevice
                (failure as? RemoteFailure)?.code == passkeyLimitReachedCode -> PasskeyCopy.limit(security?.maxPasskeys ?: 20)
                (failure as? RemoteFailure)?.passkeyUnsupported == true -> passkeyUnsupportedMessage
                failure is PasskeyFailed -> failure.shown(PasskeyCopy.addFailed)
                else -> PasskeyCopy.addFailed
            }
        }) {
            val created = api.register(authenticator, name)
            update { it.copy(passkeys = (listOf(created) + it.passkeys.filterNot { key -> key.id == created.id })) }
            tell(PasskeyCopy.added)
            naming = created
        }
    }

    fun openRename(passkey: AccountPasskey) { dialogError = null; renaming = passkey }
    fun closeNaming() { if (pending == null) { naming = null; renaming = null; dialogError = null } }

    fun rename(passkey: AccountPasskey, name: String) {
        if (pending != null || validPasskeyName(name) != null) return
        val trimmed = name.trim()
        if (trimmed == passkey.name) { naming = null; renaming = null; return }
        dialogError = null
        launchAction("rename:${passkey.id}", stepUpNeeded = false, failed = { failure ->
            dialogError = if ((failure as? RemoteFailure)?.passkeyUnsupported == true) passkeyUnsupportedMessage else PasskeyCopy.renameFailed
        }) {
            val renamed = api.rename(passkey.id, trimmed)
            update { it.copy(passkeys = it.passkeys.map { key -> if (key.id == renamed.id) renamed else key }) }
            naming = null; renaming = null
        }
    }

    fun openRemove(passkey: AccountPasskey) { if (removeBlockedReason(passkey) == null) { dialogError = null; removing = passkey } }
    fun closeRemove() { if (pending == null) { removing = null; dialogError = null } }

    fun remove(passkey: AccountPasskey) {
        if (pending != null) return
        dialogError = null
        launchAction("remove:${passkey.id}", passkeyOnlyStepUp = passkeyOnly, failed = { failure ->
            dialogError = when {
                (failure as? RemoteFailure)?.code == lastPasskeyRequiredCode -> PasskeyCopy.lastPasskey
                (failure as? RemoteFailure)?.passkeyUnsupported == true -> passkeyUnsupportedMessage
                else -> PasskeyCopy.removeFailed
            }
        }) {
            api.remove(passkey.id)
            update { it.copy(passkeys = it.passkeys.filterNot { key -> key.id == passkey.id }) }
            removing = null
            tell(PasskeyCopy.removed)
        }
    }

    fun requestSwitch() {
        if (pending != null || switchBlockedReason() != null) return
        dialogError = null
        if (passkeyOnly) turningOff = true else turningOn = true
    }

    fun closeSwitch() { if (pending == null) { turningOn = false; turningOff = false; dialogError = null } }

    private var reopenTurnOnAfterRecovery = false

    fun leaveTurnOnForRecovery(): Boolean {
        if (pending != null || !turningOn) return false
        turningOn = false; dialogError = null
        reopenTurnOnAfterRecovery = true
        return true
    }

    fun returnFromRecovery(made: Boolean = false) {
        if (!reopenTurnOnAfterRecovery) return
        reopenTurnOnAfterRecovery = false
        if (made) update { it.copy(recoveryCodeSet = true) }
        if (!passkeyOnly && switchBlockedReason() == null) turningOn = true
    }

    fun turnOnPasskeyOnly() {
        if (pending != null) return
        dialogError = null
        launchAction("passkey-only", passkeyOnlyStepUp = true, failed = { failure ->
            dialogError = when {
                (failure as? RemoteFailure)?.code == passkeyRequiredCode -> PasskeyCopy.addPasskeyFirst
                (failure as? RemoteFailure)?.code == recoveryCodeRequiredCode -> PasskeyCopy.makeRecoveryFirst
                (failure as? RemoteFailure)?.passkeyUnsupported == true -> passkeyUnsupportedMessage
                else -> PasskeyCopy.turnOnFailed
            }
        }) {
            api.setPasswordLogin(enabled = false)
            update { it.copy(passwordLogin = false) }
            turningOn = false
            tell(PasskeyCopy.onlyOn)
        }
    }

    fun turnOnPassword(password: String) {
        if (pending != null || password.length !in 12..256) return
        dialogError = null
        launchAction("passkey-only", passkeyOnlyStepUp = true, failed = { failure ->
            dialogError = if ((failure as? RemoteFailure)?.passkeyUnsupported == true) passkeyUnsupportedMessage else PasskeyCopy.passwordBackFailed
        }) {
            api.setPasswordLogin(enabled = true, password = password)
            passwordSet(password)
            update { it.copy(passwordLogin = true) }
            turningOff = false
            tell(PasskeyCopy.passwordOn)
        }
    }

    private fun update(change: (PasskeySecurity) -> PasskeySecurity) { security = security?.let(change) }

    private fun launchAction(key: String, passkeyOnlyStepUp: Boolean = false, stepUpNeeded: Boolean = true,
        failed: (Throwable) -> Unit, action: suspend () -> Unit) {
        pending = key; notice = null; error = null
        scope.launch {
            try {
                if (!stepUpNeeded) action()
                else if (passkeyOnlyStepUp && !canCreate) action()
                else confirmations.run(null, passkeyOnlyStepUp, action)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AccountConfirmationCancelled) { }
            catch (failure: Exception) { failed(failure) }
            finally { pending = null }
        }
    }

    private fun tell(text: String) { notice = text; announce(text) }
}
