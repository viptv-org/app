package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.components.AppTextField
import org.viptv.app.components.Button
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.TextButton
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette

internal const val displayNameHint = "Up to 80 characters."
internal const val displayNameFailed = "Could not save your display name. Try again."
internal const val usernameHint = "Letters, numbers, or . _ - @. Up to 80 characters."
internal const val usernameTaken = "That username is taken."
internal const val usernameChangeLimited = "You've changed your username recently. Try again tomorrow."
internal const val usernameFailed = "Could not change your username. Try again."
internal const val changeUsernameTitle = "Change your username?"

internal fun changeUsernameBody(username: String) =
    "You'll sign in as @$username from now on. Devices already signed in stay signed in."

@Composable
internal fun DisplayNameEditor(current: String, phone: Boolean, confirmations: AccountConfirmations,
    save: suspend (String) -> AccountIdentity, saved: (AccountIdentity) -> Unit, cancel: () -> Unit) {
    var value by remember { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val problem = displayNameProblem(value)
    val ready = problem == null && value.trim() != current
    fun submit() {
        if (saving || displayNameProblem(value) != null || value.trim() == current) return
        saving = true; failure = null
        scope.launch {
            try { saved(confirmations.run("Change your display name") { save(value.trim()) }) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AccountConfirmationCancelled) { }
            catch (_: Exception) { failure = displayNameFailed }
            finally { saving = false }
        }
    }
    AccountFieldEditor("Display name", phone, saving, ready, failure, { submit() }, cancel) {
        AppTextField(value, { value = it; failure = null }, Modifier.fillMaxWidth(), enabled = !saving, label = "Display name",
            autocomplete = "name", isError = problem != null,
            supportingText = { Text(problem?.message ?: displayNameHint, color = if (problem != null) Palette.danger else Palette.secondary) },
            onEscape = { if (!saving) cancel() })
    }
}

@Composable
internal fun UsernameEditor(current: String, phone: Boolean, confirmations: AccountConfirmations,
    save: suspend (String) -> AccountIdentity, saved: (AccountIdentity) -> Unit, cancel: () -> Unit) {
    var value by remember { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var fieldError by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val problem = usernameProblem(value)
    val ready = problem == null && normalizedUsername(value) != current
    fun change() {
        confirming = false
        if (saving) return
        saving = true; fieldError = null; failure = null
        scope.launch {
            try { saved(confirmations.run("Change your username") { save(normalizedUsername(value)) }) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AccountConfirmationCancelled) { }
            catch (thrown: RemoteFailure) {
                when {
                    thrown.code == usernameTakenCode -> fieldError = usernameTaken
                    thrown.code == usernameChangeLimitedCode || thrown.status == 429 -> failure = usernameChangeLimited
                    else -> failure = usernameFailed
                }
            } catch (_: Exception) { failure = usernameFailed }
            finally { saving = false }
        }
    }
    fun submit() { if (!saving && usernameProblem(value) == null && normalizedUsername(value) != current) confirming = true }
    AccountFieldEditor("Username", phone, saving, ready, failure, { submit() }, cancel) {
        val shown = fieldError ?: problem?.message
        AppTextField(value, { value = it.trim().lowercase(); fieldError = null; failure = null }, Modifier.fillMaxWidth(), enabled = !saving,
            label = "Username", autocomplete = "username", isError = shown != null,
            supportingText = { Text(shown ?: usernameHint, color = if (shown != null) Palette.danger else Palette.secondary) },
            onEscape = { if (!saving) cancel() })
    }
    if (confirming) InputAlertDialog(onDismissRequest = { confirming = false }, containerColor = Palette.surface,
        modifier = Modifier.widthIn(max = 460.dp),
        title = { Text(changeUsernameTitle) }, text = { Text(changeUsernameBody(normalizedUsername(value))) },
        confirmButton = { TextButton({ change() }) { Text("Change username") } },
        dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } })
}

@Composable
private fun AccountFieldEditor(title: String, phone: Boolean, saving: Boolean, ready: Boolean, failure: String?,
    submit: () -> Unit, cancel: () -> Unit, field: @Composable () -> Unit) {
    val close = { if (!saving) cancel() }
    val failureLine: @Composable () -> Unit = {
        failure?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.danger) }
    }
    val saveLabel: @Composable () -> Unit = {
        if (saving) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)) }
        Text("Save")
    }
    if (phone) PhoneSheet(visible = true, title = title, dismiss = close, touch = !LocalPointerHover.current,
        closeEnabled = !saving, closeLabel = "Cancel", dragEnabled = !saving) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            field()
            failureLine()
            Button(submit, Modifier.fillMaxWidth().height(48.dp), enabled = ready && !saving) { saveLabel() }
            TextButton(close, Modifier.fillMaxWidth(), enabled = !saving) { Text("Cancel") }
        }
    } else InputAlertDialog(onDismissRequest = close, containerColor = Palette.surface, modifier = Modifier.width(460.dp),
        title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { field(); failureLine() } },
        confirmButton = { TextButton(submit, enabled = ready && !saving) { saveLabel() } },
        dismissButton = { TextButton(close, enabled = !saving) { Text("Cancel") } })
}
