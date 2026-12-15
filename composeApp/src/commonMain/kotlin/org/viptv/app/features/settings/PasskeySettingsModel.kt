package org.viptv.app.features.settings

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

internal object PasskeyCopy {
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
    const val confirmOnWeb = "Confirm with a passkey on the web to change this."
    const val removeBody = "You won't be able to sign in with this passkey any more. Remove it from your password manager or device too."
    const val onlyOffNote = "Turn off password sign-in. You'll sign in with a passkey, or your recovery code if you lose them."
    const val onlyOnNote = "Only passkeys and your recovery code can sign in."
    const val addPasskeyFirst = "Add a passkey first."
    const val makeRecoveryFirst = "Make a recovery code first."
    const val turnOnBody = "Your password will be deleted and password sign-in will stop on every device. If you lose all of your passkeys, only your recovery code can get you back in."
    const val turnOnFailed = "Could not turn on passkey-only sign-in. Try again."
    const val onlyOn = "Passkey-only sign-in is on."
    const val passwordBackBody = "Choose a new password. You'll be able to sign in with it or with a passkey."
    const val passwordBackFailed = "Could not turn on password sign-in. Try again."
    const val passwordOn = "Password sign-in is on."
    const val stepUpPasswordBody = "Enter your password to continue."
    const val stepUpPasskeyBody = "Use one of your passkeys to continue."
    const val wrongPassword = "That password is not correct."
    const val tooManyAttempts = "Too many attempts. Wait a minute and try again."
    const val passkeyDidNotWork = "That passkey didn't work. Try again or use another."
    const val stepUpFailed = "Could not confirm it's you. Try again."
    fun limit(max: Int) = "You have $max passkeys, the most an account can have. Remove one to add another."
}

internal class StepUpRequest(val passkeyOnly: Boolean, val retry: suspend () -> Unit, val failed: (Throwable) -> Unit)

internal class PasskeySettingsModel(
    private val api: PasskeyAccount,
    private val authenticator: PasskeyAuthenticator,
    private val scope: CoroutineScope,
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
    var stepUp by mutableStateOf<StepUpRequest?>(null); private set
    var stepUpError by mutableStateOf<String?>(null); private set
    var stepUpPending by mutableStateOf<String?>(null); private set

    val canCreate: Boolean get() = authenticator.available
    val passkeyOnly: Boolean get() = security?.passwordLogin == false
    private val passkeys: List<AccountPasskey> get() = security?.passkeys.orEmpty()
    val atLimit: Boolean get() = security?.let { it.passkeys.size >= it.maxPasskeys } == true

    fun removeBlockedReason(passkey: AccountPasskey): String? = when {
        passkeyOnly && passkeys.size <= 1 && passkeys.any { it.id == passkey.id } -> PasskeyCopy.lastPasskey
        passkeyOnly && !canCreate -> PasskeyCopy.confirmOnWeb
        else -> null
    }

    fun switchBlockedReason(): String? {
        val current = security ?: return null
        return when {
            !canCreate -> PasskeyCopy.confirmOnWeb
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
                else -> PasskeyCopy.addFailed
            }
        }) {
            val created = api.register(authenticator, name)
            update { it.copy(passkeys = (listOf(created) + it.passkeys.filterNot { key -> key.id == created.id })) }
            notice = PasskeyCopy.added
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
        launchAction("rename:${passkey.id}", stepUpNeeded = false, failed = { dialogError = PasskeyCopy.renameFailed }) {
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
            dialogError = if ((failure as? RemoteFailure)?.code == lastPasskeyRequiredCode) PasskeyCopy.lastPasskey else PasskeyCopy.removeFailed
        }) {
            api.remove(passkey.id)
            update { it.copy(passkeys = it.passkeys.filterNot { key -> key.id == passkey.id }) }
            removing = null
            notice = PasskeyCopy.removed
        }
    }

    fun requestSwitch() {
        if (pending != null || switchBlockedReason() != null) return
        dialogError = null
        if (passkeyOnly) turningOff = true else turningOn = true
    }

    fun closeSwitch() { if (pending == null) { turningOn = false; turningOff = false; dialogError = null } }

    fun turnOnPasskeyOnly() {
        if (pending != null) return
        dialogError = null
        launchAction("passkey-only", passkeyOnlyStepUp = true, failed = { failure ->
            dialogError = when ((failure as? RemoteFailure)?.code) {
                passkeyRequiredCode -> PasskeyCopy.addPasskeyFirst
                recoveryCodeRequiredCode -> PasskeyCopy.makeRecoveryFirst
                else -> PasskeyCopy.turnOnFailed
            }
        }) {
            api.setPasswordLogin(enabled = false)
            update { it.copy(passwordLogin = false) }
            turningOn = false
            notice = PasskeyCopy.onlyOn
        }
    }

    fun turnOnPassword(password: String) {
        if (pending != null || password.length !in 12..256) return
        dialogError = null
        launchAction("passkey-only", passkeyOnlyStepUp = true, failed = { dialogError = PasskeyCopy.passwordBackFailed }) {
            api.setPasswordLogin(enabled = true, password = password)
            update { it.copy(passwordLogin = true) }
            turningOff = false
            notice = PasskeyCopy.passwordOn
        }
    }

    fun cancelStepUp() {
        if (stepUpPending != null) return
        stepUp = null; stepUpError = null
        pending = null
    }

    fun confirmWithPassword(password: String) {
        val request = stepUp ?: return
        if (stepUpPending != null || password.isEmpty()) return
        stepUpPending = "password"; stepUpError = null
        scope.launch {
            try {
                api.stepUpWithPassword(password)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                stepUpPending = null
                stepUpError = when {
                    failure is RemoteFailure && failure.code == passwordIncorrectCode -> PasskeyCopy.wrongPassword
                    failure is RemoteFailure && failure.status == 429 -> PasskeyCopy.tooManyAttempts
                    else -> PasskeyCopy.stepUpFailed
                }
                return@launch
            }
            finishStepUp(request)
        }
    }

    fun confirmWithPasskey() {
        val request = stepUp ?: return
        if (stepUpPending != null || !canCreate) return
        stepUpPending = "passkey"; stepUpError = null
        scope.launch {
            try {
                api.stepUpWithPasskey(authenticator)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                stepUpPending = null
                stepUpError = when {
                    failure is PasskeyCancelled -> null
                    failure is RemoteFailure && failure.status == 429 -> PasskeyCopy.tooManyAttempts
                    failure is RemoteFailure || failure is PasskeyFailed -> PasskeyCopy.passkeyDidNotWork
                    else -> PasskeyCopy.stepUpFailed
                }
                return@launch
            }
            finishStepUp(request)
        }
    }

    private suspend fun finishStepUp(request: StepUpRequest) {
        stepUp = null; stepUpPending = null; stepUpError = null
        try { request.retry() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { request.failed(failure) }
        finally { pending = null }
    }

    private fun update(change: (PasskeySecurity) -> PasskeySecurity) { security = security?.let(change) }

    private fun launchAction(key: String, passkeyOnlyStepUp: Boolean = false, stepUpNeeded: Boolean = true,
        failed: (Throwable) -> Unit, action: suspend () -> Unit) {
        pending = key; notice = null; error = null
        scope.launch {
            try {
                action()
                pending = null
            } catch (cancelled: CancellationException) { pending = null; throw cancelled }
            catch (failure: Exception) {
                if (stepUpNeeded && failure is RemoteFailure && failure.code == stepUpRequiredCode) {
                    if (passkeyOnlyStepUp && !canCreate) { pending = null; failed(failure); return@launch }
                    stepUpError = null
                    stepUp = StepUpRequest(passkeyOnlyStepUp || passkeyOnly, action, failed)
                } else { pending = null; failed(failure) }
            }
        }
    }
}
