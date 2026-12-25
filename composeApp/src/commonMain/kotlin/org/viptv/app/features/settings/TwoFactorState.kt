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
private const val turnOnPinTitle = "Turn on two-factor authentication"
private const val turnOffPinTitle = "Turn off two-factor authentication"

internal class TwoFactorSetupView(val setup: TotpSetup, val busy: Boolean, val error: String?, val expired: Boolean, val attempt: Int)

@Stable
internal class TwoFactorState(private val remote: RemoteConnection, private val scope: CoroutineScope,
    private val confirmations: AccountConfirmations, private val announce: (String) -> Unit) {
    var enabled by mutableStateOf<Boolean?>(null)
        private set
    var available by mutableStateOf(true)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var confirmingOff by mutableStateOf(false)
        private set
    var setup by mutableStateOf<TwoFactorSetupView?>(null)
        private set

    fun load() {
        if (loading) return
        loading = true; loadFailed = false
        scope.launch {
            try {
                val state = remote.totpEnabled()
                available = state != null
                enabled = state
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { loadFailed = true }
            finally { loading = false }
        }
    }

    fun open() {
        if (busy) return
        error = null
        if (enabled == true) confirmingOff = true else startSetup()
    }

    fun startSetup() {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try {
                val started = confirmations.run(turnOnPinTitle) { remote.startTotpSetup() }
                setup = TwoFactorSetupView(started, false, null, false, 0)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AccountConfirmationCancelled) { }
            catch (failure: Exception) {
                val current = setup
                when {
                    failure is RemoteFailure && failure.code == "totp_already_enabled" -> alreadyOn()
                    current != null -> setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_FAILED, current.expired, current.attempt)
                    else -> error = TWO_FACTOR_SETUP_FAILED
                }
            } finally { busy = false }
        }
    }

    fun verify(code: String) {
        val current = setup ?: return
        if (current.busy || current.expired) return
        setup = TwoFactorSetupView(current.setup, true, null, false, current.attempt)
        scope.launch {
            try {
                confirmations.run(turnOnPinTitle) { remote.verifyTotp(code) }
                setup = null
                enabled = true
                announce(TWO_FACTOR_ON)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AccountConfirmationCancelled) { setup = TwoFactorSetupView(current.setup, false, null, false, current.attempt) }
            catch (failure: Exception) { verifyFailed(current, failure) }
        }
    }

    private fun verifyFailed(current: TwoFactorSetupView, failure: Throwable) {
        val remoteFailure = failure as? RemoteFailure
        when {
            remoteFailure?.code == "totp_already_enabled" -> alreadyOn()
            remoteFailure?.code == "totp_setup_expired" || remoteFailure?.status == 410 ->
                setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_EXPIRED, true, current.attempt + 1)
            remoteFailure?.code == totpIncorrectCode ->
                setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_INCORRECT, false, current.attempt + 1)
            remoteFailure?.status == 429 ->
                setup = TwoFactorSetupView(current.setup, false, CODE_RATE_LIMITED, false, current.attempt + 1)
            else -> setup = TwoFactorSetupView(current.setup, false, TWO_FACTOR_SETUP_FAILED, false, current.attempt)
        }
    }

    private fun alreadyOn() {
        setup = null
        enabled = true
        announce(TWO_FACTOR_ALREADY_ON)
    }

    fun cancelSetup() {
        if (setup?.busy == true) return
        setup = null
    }

    fun turnOff() {
        confirmingOff = false
        if (busy) return
        busy = true; error = null
        scope.launch {
            try {
                confirmations.run(turnOffPinTitle) { remote.disableTotp() }
                enabled = false
                announce(TWO_FACTOR_OFF)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AccountConfirmationCancelled) { }
            catch (_: Exception) { error = TWO_FACTOR_OFF_FAILED }
            finally { busy = false }
        }
    }

    fun keepOn() { confirmingOff = false }
}

@Composable
internal fun rememberTwoFactorState(remote: RemoteConnection, confirmations: AccountConfirmations, announce: (String) -> Unit): TwoFactorState {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(announce)
    return remember(remote, confirmations) { TwoFactorState(remote, scope, confirmations) { latest(it) } }
}
