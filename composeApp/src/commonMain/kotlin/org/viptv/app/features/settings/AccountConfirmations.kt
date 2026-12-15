package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
internal const val stepUpPasswordIncorrect = "That password is not correct."
internal const val stepUpCodeIncorrect = "That code is not correct. Try again."
internal const val stepUpRateLimited = "Too many attempts. Wait a minute and try again."
internal const val stepUpFailed = "Could not confirm it's you. Try again."
internal const val passkeyStepUpElsewhere = "Confirm with a passkey on the web to change this."
internal const val accountHouseholdPinNote = "Enter the household PIN to change this account."

internal sealed interface AccountConfirmation {
    data object StepUp : AccountConfirmation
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

    suspend fun <T> run(householdPinTitle: String, write: suspend () -> T): T {
        var steppedUp = false
        var unlocked = false
        while (true) {
            try { return write() }
            catch (failure: RemoteFailure) {
                val confirmation = when {
                    failure.code == stepUpRequiredCode && !steppedUp -> { steppedUp = true; AccountConfirmation.StepUp }
                    failure.code == parentRequiredCode && !unlocked -> { unlocked = true; AccountConfirmation.HouseholdPin(householdPinTitle) }
                    else -> throw failure
                }
                if (!ask(confirmation)) throw AccountConfirmationCancelled()
            }
        }
    }
}

@Composable
internal fun AccountConfirmationDialogs(confirmations: AccountConfirmations, totpEnabled: Boolean,
    stepUp: suspend (String, String?) -> Unit, unlockHousehold: suspend (String) -> Unit) {
    when (val showing = confirmations.showing) {
        AccountConfirmation.StepUp -> StepUpDialog(totpEnabled, stepUp, confirmations::finish)
        is AccountConfirmation.HouseholdPin -> AccountHouseholdPinDialog(showing.title, unlockHousehold, confirmations::finish)
        null -> Unit
    }
}

@Composable
internal fun StepUpDialog(totpEnabled: Boolean, verify: suspend (String, String?) -> Unit, done: (Boolean) -> Unit) {
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var needsCode by remember { mutableStateOf(totpEnabled) }
    var checking by remember { mutableStateOf(false) }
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
    val cancel = { if (!checking) done(false) }
    AlertDialog(onDismissRequest = cancel, containerColor = Palette.surface, modifier = Modifier.widthIn(max = 460.dp),
        title = { Text(stepUpTitle) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stepUpBody, color = Palette.secondary)
            AppTextField(password, { password = it; passwordError = null; failure = null }, Modifier.fillMaxWidth(), enabled = !checking,
                label = "Password", visualTransformation = PasswordVisualTransformation(), autocomplete = "current-password",
                isError = passwordError != null, supportingText = passwordError?.let { message -> { Text(message, color = Palette.danger) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), onEscape = cancel)
            if (needsCode) AuthenticationCodeField(code, { next ->
                code = next; codeError = null; failure = null
                if (next.length == authenticationCodeLength && password.isNotEmpty()) submit()
            }, Modifier.fillMaxWidth(), enabled = !checking, error = codeError, onEscape = cancel)
            failure?.let { Text(it, color = Palette.danger) }
        } },
        confirmButton = { TextButton(::submit, enabled = !checking && ready()) {
            if (checking) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)); Text("Checking…") } else Text("Continue")
        } },
        dismissButton = { TextButton(cancel, enabled = !checking) { Text("Cancel") } })
}

@Composable
private fun AccountHouseholdPinDialog(title: String, unlock: suspend (String) -> Unit, done: (Boolean) -> Unit) {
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
