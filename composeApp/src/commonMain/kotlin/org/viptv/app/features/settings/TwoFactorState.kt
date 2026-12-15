package org.viptv.app.features.settings

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

internal const val TWO_FACTOR_ON = "Two-factor authentication is on."
internal const val TWO_FACTOR_OFF = "Two-factor authentication is off."
internal const val TWO_FACTOR_ALREADY_ON = "Two-factor authentication is already on."
internal const val TWO_FACTOR_SETUP_FAILED = "Could not set up two-factor authentication. Try again."
internal const val TWO_FACTOR_OFF_FAILED = "Could not turn off two-factor authentication. Try again."
internal const val TWO_FACTOR_SETUP_EXPIRED = "This setup expired. Start again."
internal const val TWO_FACTOR_SETUP_INCORRECT = "That code is not correct. Check the time on your device and try again."
internal const val STEP_UP_FAILED = "Could not confirm it's you. Try again."

internal enum class TwoFactorDialog { TurnOff, StepUp, ParentPin }

internal class TwoFactorSetupView(val setup: TotpSetup, val busy: Boolean, val error: String?, val expired: Boolean, val attempt: Int)

@Stable
internal class TwoFactorState(private val remote: RemoteConnection, private val scope: CoroutineScope) {
    var enabled by mutableStateOf<Boolean?>(null)
        private set
    var available by mutableStateOf(true)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var dialog by mutableStateOf<TwoFactorDialog?>(null)
        private set
    var setup by mutableStateOf<TwoFactorSetupView?>(null)
        private set
    var stepUpError by mutableStateOf<String?>(null)
        private set
    var stepUpAttempt by mutableStateOf(0)
        private set
    var stepUpNeedsCode by mutableStateOf(false)
        private set
    var parentError by mutableStateOf<String?>(null)
        private set
    private var retry: (suspend () -> Unit)? = null
    private var retryFailure: (Throwable) -> Unit = {}

    fun load() {
        scope.launch {
            try {
                val state = remote.totpEnabled()
                available = state != null
                enabled = state
                loadFailed = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { loadFailed = true }
        }
    }

    fun open() {
        if (busy) return
        notice = null; error = null
        if (enabled == true) dialog = TwoFactorDialog.TurnOff else startSetup()
    }

    fun startSetup() {
        perform(onFailure = { failure ->
            val current = setup
            when {
                failure is RemoteFailure && failure.code == "totp_already_enabled" -> alreadyOn()
                current != null -> setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_FAILED, current.expired, current.attempt)
                else -> error = TWO_FACTOR_SETUP_FAILED
            }
        }) {
            val started = remote.startTotpSetup()
            setup = TwoFactorSetupView(started, false, null, false, 0)
        }
    }

    fun verify(code: String) {
        val current = setup ?: return
        if (current.busy || current.expired) return
        setup = TwoFactorSetupView(current.setup, true, null, false, current.attempt)
        scope.launch {
            try {
                remote.verifyTotp(code)
                setup = null
                enabled = true
                notice = TWO_FACTOR_ON
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                val restricted = remote.parentRestriction(failure)
                when {
                    restricted is ParentAuthorizationRequired -> {
                        setup = TwoFactorSetupView(current.setup, false, null, false, current.attempt)
                        askParent({ remote.verifyTotp(code); setup = null; enabled = true; notice = TWO_FACTOR_ON }) { verifyFailed(current, it) }
                    }
                    else -> verifyFailed(current, failure)
                }
            }
        }
    }

    private fun verifyFailed(current: TwoFactorSetupView, failure: Throwable) {
        val remoteFailure = failure as? RemoteFailure
        when {
            remoteFailure?.code == "totp_already_enabled" -> alreadyOn()
            remoteFailure?.code == "totp_setup_expired" || remoteFailure?.status == 410 ->
                setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_EXPIRED, true, current.attempt + 1)
            remoteFailure?.code == "totp_incorrect" ->
                setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_INCORRECT, false, current.attempt + 1)
            remoteFailure?.status == 429 ->
                setup = TwoFactorSetupView(current.setup, false, CODE_RATE_LIMITED, false, current.attempt + 1)
            else -> setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_FAILED, false, current.attempt)
        }
    }

    private fun alreadyOn() {
        setup = null
        enabled = true
        notice = TWO_FACTOR_ALREADY_ON
    }

    fun cancelSetup() {
        if (setup?.busy == true) return
        setup = null
    }

    fun turnOff() {
        dialog = null
        perform(onFailure = { error = TWO_FACTOR_OFF_FAILED }) {
            remote.disableTotp()
            enabled = false
            notice = TWO_FACTOR_OFF
        }
    }

    fun dismissDialog() {
        if (busy) return
        dialog = null
        retry = null
        stepUpError = null
        parentError = null
    }

    fun stepUp(password: String, code: String?) {
        if (busy) return
        busy = true; stepUpError = null
        scope.launch {
            try {
                remote.stepUp(password, code?.takeIf { it.isNotEmpty() })
            } catch (cancelled: CancellationException) { busy = false; throw cancelled }
            catch (_: StepUpCodeRequired) {
                busy = false; stepUpNeedsCode = true
                return@launch
            } catch (failure: Exception) {
                busy = false
                val remoteFailure = failure as? RemoteFailure
                stepUpError = when {
                    remoteFailure?.code == passwordIncorrectCode -> passwordIncorrectMessage
                    remoteFailure?.code == "totp_incorrect" -> CODE_INCORRECT
                    remoteFailure?.code == "totp_required" -> { stepUpNeedsCode = true; CODE_INCORRECT }
                    remoteFailure?.status == 429 -> CODE_RATE_LIMITED
                    else -> STEP_UP_FAILED
                }
                stepUpAttempt++
                return@launch
            }
            busy = false
            dialog = null
            resume()
        }
    }

    fun unlockParent(pin: String) {
        if (busy) return
        busy = true; parentError = null
        scope.launch {
            try {
                if (!validParentPin(pin)) throw RemoteFailure(400, "Use 4 to 8 digits.")
                remote.unlockParent(pin)
            } catch (cancelled: CancellationException) { busy = false; throw cancelled }
            catch (failure: Exception) {
                busy = false
                parentError = when {
                    failure is RemoteFailure && failure.status == 400 -> failure.message
                    failure is RemoteFailure && failure.status == 403 -> "That parent PIN was not accepted. Try again."
                    failure is RemoteFailure && failure.status == 429 -> "Too many PIN attempts. Wait before trying again."
                    else -> "Could not unlock parental controls. Try again."
                }
                return@launch
            }
            busy = false
            dialog = null
            resume()
        }
    }

    private fun resume() {
        val action = retry ?: return
        val failed = retryFailure
        retry = null
        perform(failed, action)
    }

    private fun askParent(action: suspend () -> Unit, onFailure: (Throwable) -> Unit) {
        retry = action; retryFailure = onFailure
        parentError = null
        dialog = TwoFactorDialog.ParentPin
    }

    private fun perform(onFailure: (Throwable) -> Unit, action: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                val restricted = remote.parentRestriction(failure)
                when {
                    failure is RemoteFailure && failure.status == 403 && failure.code == "step_up_required" -> {
                        retry = action; retryFailure = onFailure
                        stepUpError = null
                        stepUpNeedsCode = enabled == true
                        dialog = TwoFactorDialog.StepUp
                    }
                    restricted is ParentAuthorizationRequired -> askParent(action, onFailure)
                    else -> onFailure(failure)
                }
            } finally { busy = false }
        }
    }
}

@Composable
internal fun rememberTwoFactorState(remote: RemoteConnection): TwoFactorState {
    val scope = rememberCoroutineScope()
    return remember(remote) { TwoFactorState(remote, scope) }
}
