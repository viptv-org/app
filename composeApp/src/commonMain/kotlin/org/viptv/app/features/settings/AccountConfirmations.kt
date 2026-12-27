package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import org.viptv.app.components.FormFailure
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.SecureWindow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.viptv.app.components.AppTextField
import org.viptv.app.components.AuthenticationCodeField
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TextButton
import org.viptv.app.components.authenticationCodeLength
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette

internal const val stepUpTitle = "Confirm it's you"
internal const val stepUpBody = "Enter your password to continue."
internal const val stepUpPasskeyBody = "Use one of your passkeys to continue."
internal const val stepUpPasskeyFailed = "That passkey didn't work. Try again or use another."
internal const val passkeyWaiting = "Waiting for passkey…"
internal const val stepUpPasswordIncorrect = "That password is not correct."
internal const val stepUpCodeIncorrect = "That code is not correct. Try again."
internal const val stepUpRateLimited = "Too many attempts. Wait a minute and try again."
internal const val stepUpFailed = "Could not confirm it's you. Try again."
internal const val passkeyStepUpElsewhere = "Confirm with a passkey on the web to change this."
internal const val accountHouseholdPinNote = "Enter the household PIN to change this account."

internal sealed interface AccountConfirmation {
    data class StepUp(val passkeyOnly: Boolean) : AccountConfirmation
    data class HouseholdPin(val title: String) : AccountConfirmation
}

internal class AccountConfirmationCancelled : Exception("The confirmation was cancelled.")

@Stable
internal class AccountConfirmations {
    var showing by mutableStateOf<AccountConfirmation?>(null)
        private set
    private var answer: CompletableDeferred<Boolean>? = null

    fun finish(confirmed: Boolean) { answer?.complete(confirmed) }

    private suspend fun ask(confirmation: AccountConfirmation): Boolean {
        answer?.complete(false)
        val next = CompletableDeferred<Boolean>()
        answer = next
        showing = confirmation
        return try { next.await() } finally {
            if (answer === next) { answer = null; showing = null }
        }
    }

    suspend fun <T> run(householdPinTitle: String?, passkeyOnly: Boolean = false, write: suspend () -> T): T {
        var steppedUp = false
        var unlocked = false
        while (true) {
            try { return write() }
            catch (failure: RemoteFailure) {
                val confirmation = when {
                    failure.code == stepUpRequiredCode && !steppedUp -> { steppedUp = true; AccountConfirmation.StepUp(passkeyOnly) }
                    failure.code == parentRequiredCode && !unlocked && householdPinTitle != null ->
                        { unlocked = true; AccountConfirmation.HouseholdPin(householdPinTitle) }
                    else -> throw failure
                }
                if (!ask(confirmation)) throw AccountConfirmationCancelled()
            }
        }
    }
}

@Composable
internal fun AccountConfirmationDialogs(confirmations: AccountConfirmations, totpEnabled: Boolean, passkeyOnlyAccount: Boolean,
    passkeyCount: Int, actions: AccountSecurityActions) {
    when (val showing = confirmations.showing) {
        is AccountConfirmation.StepUp -> StepUpDialog(totpEnabled, showing.passkeyOnly || passkeyOnlyAccount,
            actions.passkeyStepUp?.takeIf { passkeyCount > 0 }, actions.stepUp, confirmations::finish)
        is AccountConfirmation.HouseholdPin -> AccountHouseholdPinDialog(showing.title, actions.unlockHousehold, confirmations::finish)
        null -> Unit
    }
}

@Composable
internal fun StepUpDialog(totpEnabled: Boolean, passkeyOnly: Boolean, passkey: (suspend () -> Unit)?,
    verify: suspend (String, String?) -> Unit, done: (Boolean) -> Unit) {
    SecureWindow(dialog = true)
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var needsCode by remember { mutableStateOf(totpEnabled) }
    var checking by remember { mutableStateOf(false) }
    var waitingForPasskey by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var codeError by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun ready() = password.isNotEmpty() && (!needsCode || code.length == authenticationCodeLength)
    fun submit() {
        if (checking || !ready()) return
        checking = true; passwordError = null; codeError = null; failure = null
        scope.launch {
            try {
                verify(password, code.takeIf { needsCode })
                done(true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (thrown: RemoteFailure) {
                when {
                    thrown.code == passwordIncorrectCode -> { passwordError = stepUpPasswordIncorrect; password = "" }
                    thrown.code == totpIncorrectCode -> { codeError = stepUpCodeIncorrect; code = "" }
                    thrown.code == totpRequiredCode -> needsCode = true
                    thrown.status == 429 -> failure = stepUpRateLimited
                    else -> failure = stepUpFailed
                }
            } catch (_: Exception) { failure = stepUpFailed }
            finally { checking = false }
        }
    }
    fun confirmWithPasskey() {
        val prove = passkey ?: return
        if (checking) return
        checking = true; waitingForPasskey = true; passwordError = null; codeError = null; failure = null
        scope.launch {
            try { prove(); done(true) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: PasskeyCancelled) { }
            catch (thrown: RemoteFailure) {
                failure = when {
                    thrown.status == 429 -> stepUpRateLimited
                    thrown.passkeyUnsupported -> passkeyUnsupportedMessage
                    else -> stepUpPasskeyFailed
                }
            }
            catch (thrown: PasskeyFailed) { failure = thrown.shown(stepUpPasskeyFailed) }
            catch (_: Exception) { failure = stepUpFailed }
            finally { checking = false; waitingForPasskey = false }
        }
    }
    val cancel = { if (!checking) done(false) }
    val passkeyLabel: @Composable (String) -> Unit = { label ->
        if (waitingForPasskey) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)); Text(passkeyWaiting) } else Text(label)
    }
    InputAlertDialog(onDismissRequest = cancel, containerColor = Palette.surface, modifier = Modifier.widthIn(max = 460.dp),
        title = { Text(stepUpTitle) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (passkeyOnly) stepUpPasskeyBody else stepUpBody, color = Palette.secondary)
            if (!passkeyOnly) AppTextField(password, { password = it; passwordError = null; failure = null }, Modifier.fillMaxWidth(), enabled = !checking,
                label = "Password", visualTransformation = PasswordVisualTransformation(), autocomplete = "current-password",
                isError = passwordError != null, supportingText = passwordError?.let { message -> { Text(message, color = Palette.danger) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), onEscape = cancel)
            if (!passkeyOnly && needsCode) AuthenticationCodeField(code, { next ->
                code = next; codeError = null; failure = null
                if (next.length == authenticationCodeLength && password.isNotEmpty()) submit()
            }, Modifier.fillMaxWidth(), enabled = !checking, error = codeError, onEscape = cancel,
                fill = { code = it; codeError = null; failure = null })
            FormFailure(failure)
            if (!passkeyOnly && passkey != null) TextButton({ confirmWithPasskey() }, enabled = !checking) { passkeyLabel("Use a passkey instead") }
        } },
        confirmButton = {
            if (passkeyOnly) TextButton({ confirmWithPasskey() }, enabled = !checking && passkey != null) { passkeyLabel("Use a passkey") }
            else TextButton({ submit() }, enabled = !checking && ready()) {
                if (checking && !waitingForPasskey) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)); Text("Checking…") } else Text("Continue")
            }
        },
        dismissButton = { TextButton(cancel, enabled = !checking) { Text("Cancel") } })
}

@Composable
private fun AccountHouseholdPinDialog(title: String, unlock: suspend (String) -> Unit, done: (Boolean) -> Unit) {
    SecureWindow(dialog = true)
    var checking by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    HouseholdPinDialog(title, checking, failure, { if (!checking) done(false) }, submit = { pin ->
        if (!checking) {
            checking = true; failure = null
            scope.launch {
                try { unlock(pin); done(true) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (thrown: Exception) { failure = thrown.message ?: "Incorrect PIN. Try again." }
                finally { checking = false }
            }
        }
    }, note = accountHouseholdPinNote)
}
