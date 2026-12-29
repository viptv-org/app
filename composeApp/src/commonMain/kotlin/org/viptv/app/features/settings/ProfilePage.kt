package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.FormFailure
import org.viptv.app.components.FormSave
import org.viptv.app.components.AppTextField
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.SecureWindow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import org.viptv.app.components.pageBottomClearance
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.dangerInk
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.rememberFormSave
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.connection.KidsPolicy
import org.viptv.app.connection.Profile
import org.viptv.app.features.entry.AvatarPick
import org.viptv.app.features.entry.AvatarPicker
import org.viptv.app.features.entry.AvatarPickerLayout
import org.viptv.app.features.entry.ProfileAvatar
import org.viptv.app.features.entry.profileWriteRunning
import org.viptv.app.features.entry.requiresLocalPin
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.PROFILE_KIDS
import org.viptv.app.state.PROFILE_LIMITS
import org.viptv.app.state.PROFILE_PIN
import org.viptv.app.state.PROFILE_RENAME
import org.viptv.app.state.profileAvatarTarget
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.theme.Palette

internal data class ProfilePageValues(
    val profile: Profile,
    val local: Boolean,
    val kids: Boolean = false,
    val maxAge: Int? = null,
    val approvedTitles: Int? = null,
    val householdPinConfigured: Boolean = false,
    val householdUnlocked: Boolean = false,
    val householdRestricted: Boolean = false,
    val audioLanguage: String? = null,
    val subtitleLanguage: String? = null,
    val canDelete: Boolean = true,
    val policy: KidsPolicy? = null,
    val loading: Boolean = false,
) {
    val pinRequired get() = profile.requiresLocalPin(local)
    val householdPinRequired get() = householdPinConfigured && !householdUnlocked
    val householdGated get() = householdRestricted && householdPinConfigured
    val kidsAskPin get() = if (kids) householdGated else householdPinRequired
    val limitsKnown get() = policy != null
    val limitsLoading get() = loading && !limitsKnown
    fun kidsPolicy(): KidsPolicy? = policy?.copy(enabled = kids, max_age = maxAge ?: policy.max_age)
}

internal data class ProfilePageActions(
    val rename: (String, String, String) -> Unit = { _, _, _ -> },
    val avatar: (AvatarPick, String, String) -> Unit = { _, _, _ -> },
    val kids: (Boolean, String) -> Unit = { _, _ -> },
    val maturity: (String?, String?, Boolean, String) -> Unit = { _, _, _, _ -> },
    val approvedTitles: () -> Unit = {},
    val lock: (String, String) -> Unit = { _, _ -> },
    val parentalControls: () -> Unit = {},
    val language: () -> Unit = {},
    val delete: (String, String) -> Unit = { _, _ -> },
)

internal data class MaturitySelection(val movie: String?, val series: String?, val unrated: Boolean)

internal const val LIMITS_UNKNOWN = "Unavailable"
internal const val LIMITS_LOADING = "Loading…"

internal fun limitsUnknownNote(values: ProfilePageValues): String = when {
    values.limitsLoading -> LIMITS_LOADING
    values.householdPinRequired -> "Enter the parent PIN to manage this household."
    else -> "Open Parental controls to try again."
}

internal fun maturityLimitValue(values: ProfilePageValues): String? {
    if (!values.kids) return "All ratings"
    val policy = values.policy ?: return LIMITS_UNKNOWN.takeUnless { values.limitsLoading }
    if (policy.movie_rating == null && policy.series_rating == null) return "All ratings"
    return listOfNotNull(
        policy.movie_rating?.let { "Movies up to $it" },
        policy.series_rating?.let { "Series up to $it" },
    ).joinToString(" · ")
}

internal fun approvedTitlesValue(values: ProfilePageValues): String? = when {
    values.approvedTitles != null -> values.approvedTitles.toString()
    values.limitsLoading -> null
    values.loading -> LIMITS_LOADING
    else -> LIMITS_UNKNOWN
}

internal fun languageSummary(audio: String?, subtitle: String?): String {
    val parts = listOfNotNull(audio?.takeIf(String::isNotBlank), subtitle?.takeIf(String::isNotBlank))
    return if (parts.isEmpty()) "Original language" else parts.joinToString(" · ")
}

internal class ProfileDialogs {
    var name by mutableStateOf(false)
    var avatar by mutableStateOf(false)
    var lock by mutableStateOf(false)
    var maturity by mutableStateOf(false)
    var delete by mutableStateOf(false)
    var householdPinTitle by mutableStateOf<String?>(null)
    var householdPinTarget by mutableStateOf<MutationTarget?>(null)
    var householdPinFor by mutableStateOf<((String) -> Unit)?>(null)

    fun close() {
        name = false; avatar = false; lock = false; maturity = false; delete = false
        clearHouseholdPin()
    }

    fun clearHouseholdPin() { householdPinTitle = null; householdPinTarget = null; householdPinFor = null }

    fun requireHouseholdPin(title: String, target: MutationTarget, action: (String) -> Unit) {
        householdPinTitle = title; householdPinTarget = target; householdPinFor = action
    }

    fun chooseAvatar(pick: AvatarPick, pin: String, values: ProfilePageValues, actions: ProfilePageActions) {
        avatar = false
        if (values.householdGated) requireHouseholdPin("Change this profile’s avatar", profileAvatarTarget(values.profile.id)) { actions.avatar(pick, pin, it) }
        else actions.avatar(pick, pin, "")
    }

    fun householdPinIf(needed: Boolean, title: String, target: MutationTarget, action: (String) -> Unit) {
        if (needed) requireHouseholdPin(title, target, action) else action("")
    }

    fun toggleKids(values: ProfilePageValues, actions: ProfilePageActions) {
        val target = profileMutationTarget(PROFILE_KIDS)
        householdPinIf(values.kidsAskPin, if (values.kids) "Turn off Kids profile" else "Turn on Kids profile", target) {
            actions.kids(!values.kids, it)
        }
    }

    fun saveName(name: String, pin: String, values: ProfilePageValues, actions: ProfilePageActions, form: FormSave) {
        this.name = !values.householdGated
        form.sent()
        householdPinIf(values.householdGated, "Change this profile’s name", profileMutationTarget(PROFILE_RENAME)) { actions.rename(name, pin, it) }
    }

    fun deleteProfile(pin: String, values: ProfilePageValues, actions: ProfilePageActions, form: FormSave) {
        delete = !values.householdGated
        form.sent()
        householdPinIf(values.householdGated, "Delete this profile", profileMutationTarget(PROFILE_DELETE)) { actions.delete(pin, it) }
    }

    fun chooseMaturity(selection: MaturitySelection, values: ProfilePageValues, actions: ProfilePageActions, form: FormSave) {
        val pinFirst = values.householdGated || values.householdPinRequired
        maturity = !pinFirst
        form.sent()
        householdPinIf(pinFirst, "Change the maturity limit", profileMutationTarget(PROFILE_LIMITS)) {
            actions.maturity(selection.movie, selection.series, selection.unrated, it)
        }
    }
}

@Composable
internal fun rememberProfileDialogs(profileId: String, saved: Long): ProfileDialogs {
    val dialogs = remember(profileId) { ProfileDialogs() }
    val seen = remember(profileId) { mutableStateOf(saved) }
    SideEffect {
        if (seen.value != saved) {
            seen.value = saved
            dialogs.close()
        }
    }
    return dialogs
}

@Composable
internal fun ProfileSettingsPage(values: ProfilePageValues?, busy: Boolean, error: String?, saved: Long,
    retry: (() -> Unit)?, actions: ProfilePageActions, layout: SettingsLayout) {
    val dialogs = rememberProfileDialogs(values?.profile?.id.orEmpty(), saved)
    val avatarTarget = profileAvatarTarget(values?.profile?.id.orEmpty())
    val kidsTarget = profileMutationTarget(PROFILE_KIDS)
    val writeRunning = profileWriteRunning()
    val blocked = busy || writeRunning
    if (values == null) {
        Text("Choose a profile to edit it.", Modifier.padding(32.dp), color = Palette.secondary)
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(layout == SettingsLayout.Phone)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (layout != SettingsLayout.Phone) SettingsPaneTitle("Profile")
        Surface(shape = RoundedCornerShape(14.dp), color = Palette.surface) {
            Column {
                ProfileRow("Name", value = values.profile.name, enabled = !blocked) { dialogs.name = true }
                SettingsDividerLine()
                Column(Modifier.revealedOnFailure(avatarTarget)) {
                    ProfileRow("Avatar", leading = { ProfileAvatar(values.profile, 32.dp, 10.dp) }, enabled = !blocked) { dialogs.avatar = true }
                    if (!values.householdGated) MutationFailure(avatarTarget, Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp))
                }
                if (!values.local) {
                    SettingsDividerLine()
                    Column(Modifier.revealedOnFailure(kidsTarget)) {
                        ProfileRow("Kids profile",
                            note = if (values.limitsKnown) "Limits titles, search and Live for this profile."
                            else limitsUnknownNote(values),
                            checked = values.kids, enabled = !blocked) {
                            if (values.limitsKnown) dialogs.toggleKids(values, actions) else actions.parentalControls()
                        }
                        if (!values.kidsAskPin) MutationFailure(kidsTarget, Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp))
                    }
                    SettingsDividerLine()
                    ProfileRow("Maturity limit",
                        note = if (values.limitsKnown) "Titles above this rating are hidden for this profile"
                        else limitsUnknownNote(values),
                        value = maturityLimitValue(values), enabled = !blocked) {
                        if (values.limitsKnown) dialogs.maturity = true else actions.parentalControls()
                    }
                    if (values.kids) {
                        SettingsDividerLine()
                        ProfileRow("Approved titles",
                            note = if (values.limitsKnown) "Only these titles show in the kids library"
                            else limitsUnknownNote(values),
                            value = approvedTitlesValue(values), enabled = !busy) {
                            if (values.limitsKnown) actions.approvedTitles() else actions.parentalControls()
                        }
                    }
                }
                SettingsDividerLine()
                if (values.local) {
                    ProfileRow("Profile lock", note = "Ask for a PIN before this profile opens",
                        checked = values.profile.locked, enabled = !blocked) { dialogs.lock = true }
                } else {
                    ProfileRow("Profile lock", note = "Ask for a PIN before this profile opens", enabled = !busy) {
                        actions.parentalControls()
                    }
                }
                SettingsDividerLine()
                ProfileRow("Language", note = "Default audio and subtitles for this profile",
                    value = languageSummary(values.audioLanguage, values.subtitleLanguage), enabled = !busy) { actions.language() }
            }
        }
        error?.let { Text(it, Modifier.padding(top = 8.dp), color = Palette.danger) }
        if (error != null && retry != null) TextButton(retry, enabled = !busy) { Text("Retry") }
        if (blocked) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (values.canDelete) {
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(14.dp), color = Palette.surface) {
                ProfileRow("Delete profile", danger = true, enabled = !blocked) { dialogs.delete = true }
            }
        }
    }
    ProfileDialogsContent(dialogs, values, blocked, actions,
        if (layout == SettingsLayout.Phone) AvatarPickerLayout.Phone else AvatarPickerLayout.Desktop)
}

@Composable
internal fun ProfileDialogsContent(dialogs: ProfileDialogs, values: ProfilePageValues, busy: Boolean,
    actions: ProfilePageActions, avatarLayout: AvatarPickerLayout) {
    if (dialogs.name) {
        val form = rememberFormSave(profileMutationTarget(PROFILE_RENAME))
        ProfileNameDialog(values.profile.name, values.pinRequired, busy, form.failure,
            dismiss = { if (!busy) dialogs.name = false },
            save = { name, pin -> dialogs.saveName(name, pin, values, actions, form) }, pending = form.pending)
    }
    if (dialogs.avatar) AvatarPicker(values.profile, busy, avatarLayout, { if (!busy) dialogs.avatar = false },
        choose = { pick, pin -> dialogs.chooseAvatar(pick, pin, values, actions) })
    if (dialogs.lock) {
        val form = rememberFormSave(profileMutationTarget(PROFILE_PIN))
        ProfileLockDialog(values.profile.locked, values.pinRequired, busy, form.failure,
            dismiss = { if (!busy) dialogs.lock = false }, save = { old, next -> form.sent(); actions.lock(old, next) }, pending = form.pending)
    }
    if (dialogs.maturity) values.policy?.let { policy ->
        val form = rememberFormSave(profileMutationTarget(PROFILE_LIMITS))
        MaturityLimitDialog(policy, busy, form.failure, { if (!busy) dialogs.maturity = false }, pending = form.pending) { movie, series, unrated ->
            dialogs.chooseMaturity(MaturitySelection(movie, series, unrated), values, actions, form) }
    }
    if (dialogs.delete) {
        val form = rememberFormSave(profileMutationTarget(PROFILE_DELETE))
        DeleteProfileDialog(values.profile.name, values.pinRequired, busy, form.failure,
            dismiss = { if (!busy) dialogs.delete = false },
            delete = { pin -> dialogs.deleteProfile(pin, values, actions, form) }, pending = form.pending)
    }
    dialogs.householdPinTitle?.let { title ->
        val save = rememberHouseholdPinSave(dialogs, busy)
        HouseholdPinDialog(title, save.pending, save.failure, { if (!save.pending) dialogs.clearHouseholdPin() }, submit = save.submit)
    }
}

internal class HouseholdPinSave(val pending: Boolean, val failure: String?, val submit: (String) -> Unit)

@Composable
internal fun rememberHouseholdPinSave(dialogs: ProfileDialogs, busy: Boolean): HouseholdPinSave {
    val form = dialogs.householdPinTarget?.let { rememberFormSave(it) }
    return HouseholdPinSave(busy || form?.pending == true, form?.failure) { pin ->
        form?.sent?.invoke()
        dialogs.householdPinFor?.invoke(pin)
    }
}

@Composable
private fun SettingsDividerLine() = HorizontalDivider(color = Palette.raised, thickness = 1.dp)

@Composable
internal fun ProfileRow(label: String, note: String? = null, value: String? = null, checked: Boolean? = null,
    danger: Boolean = false, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null, action: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val affordance = if (checked != null)
        Modifier.pointerToggleable(checked, enabled = enabled, role = Role.Switch, shape = shape, onValueChange = { action() })
    else Modifier.pointerClickable(enabled = enabled, shape = shape, onClick = action)
    Row(Modifier.fillMaxWidth().then(affordance).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        leading?.invoke()
        SettingsValueRow(label, value, Modifier.weight(1f), note = note, nameColor = if (danger) dangerInk(enabled) else Palette.text)
        if (checked != null) Switch(checked, null)
        if (!danger && checked == null) Icon(Lucide.ChevronRight, null, Modifier.size(17.dp), tint = Palette.tertiary)
    }
}

@Composable
internal fun ProfileNameDialog(name: String, pinRequired: Boolean, busy: Boolean, failure: String?, dismiss: () -> Unit,
    save: (String, String) -> Unit, pending: Boolean = false) {
    val blocked = busy || pending
    var typed by remember(name) { mutableStateOf(name) }
    var pin by remember(name) { mutableStateOf("") }
    val valid = typed.isNotBlank() && typed != name && (!pinRequired || pin.length in 4..8)
    InputAlertDialog(onDismissRequest = { if (!blocked) dismiss() }, title = { Text("Name") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppTextField(typed, { if (it.length <= 64) typed = it }, label = "Name",
                enabled = !blocked, modifier = Modifier.fillMaxWidth(), onEscape = { if (!blocked) dismiss() })
            if (pinRequired) ProfilePinField("Current PIN", pin, { pin = it }, !blocked, onEscape = { if (!blocked) dismiss() })
            FormFailure(failure)
        } },
        confirmButton = { TextButton({ if (!blocked && valid) save(typed, pin) }, enabled = !blocked && valid) {
            FormSaveLabel(pending, "Save")
        } },
        dismissButton = { TextButton(dismiss, enabled = !blocked) { Text("Cancel") } })
}

@Composable
internal fun ProfileLockDialog(locked: Boolean, pinRequired: Boolean, busy: Boolean, failure: String?, dismiss: () -> Unit,
    save: (String, String) -> Unit, pending: Boolean = false) {
    val blocked = busy || pending
    var old by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    val needsOld = pinRequired && locked
    val valid = (!needsOld || old.length in 4..8) && (next.length in 4..8 || (locked && next.isEmpty()))
    InputAlertDialog(onDismissRequest = { if (!blocked) dismiss() }, title = { Text(if (locked) "Change profile PIN" else "Set profile PIN") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Ask for a PIN before this profile opens.", color = Palette.secondary)
            if (needsOld) ProfilePinField("Current PIN", old, { old = it }, !blocked, onEscape = { if (!blocked) dismiss() })
            ProfilePinField(if (locked) "New PIN (blank removes the lock)" else "New PIN", next, { next = it }, !blocked, onEscape = { if (!blocked) dismiss() })
            FormFailure(failure)
        } },
        confirmButton = {
            if (locked && next.isEmpty()) DangerConfirmButton("Remove PIN", onClick = { if (!blocked && valid) save(old, next) },
                enabled = !blocked && valid, pending = pending, pendingLabel = "Saving…")
            else TextButton({ if (!blocked && valid) save(old, next) }, enabled = !blocked && valid) {
                FormSaveLabel(pending, "Save PIN")
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !blocked) { Text("Cancel") } })
}

@Composable
private fun ProfilePinField(label: String, value: String, change: (String) -> Unit, enabled: Boolean, onEscape: (() -> Unit)? = null) {
    SecureWindow(dialog = true)
    AppTextField(value, { change(it.filter(Char::isDigit).take(8)) }, Modifier.fillMaxWidth(), enabled = enabled,
        label = label, visualTransformation = PasswordVisualTransformation(), autocomplete = "one-time-code",
        onEscape = onEscape,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
}

@Composable
internal fun DeleteProfileDialog(name: String, pinRequired: Boolean, busy: Boolean, failure: String?, dismiss: () -> Unit,
    delete: (String) -> Unit, pending: Boolean = false) {
    val blocked = busy || pending
    var pin by remember(name) { mutableStateOf("") }
    val valid = !pinRequired || pin.length in 4..8
    InputAlertDialog(onDismissRequest = { if (!blocked) dismiss() }, title = { Text("Delete $name?") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("This permanently removes this profile’s watch history, favorites and preferences.")
            if (pinRequired) ProfilePinField("Current PIN", pin, { pin = it }, !blocked, onEscape = { if (!blocked) dismiss() })
            FormFailure(failure)
        } },
        confirmButton = { DangerConfirmButton("Delete profile", onClick = { if (!blocked && valid) delete(pin) }, enabled = !blocked && valid, pending = pending, pendingLabel = "Deleting…") },
        dismissButton = { TextButton(dismiss, enabled = !blocked) { Text("Cancel") } })
}

@Composable
internal fun MaturityLimitDialog(policy: KidsPolicy, busy: Boolean, failure: String?, dismiss: () -> Unit,
    pending: Boolean = false, save: (String?, String?, Boolean) -> Unit) {
    var movie by remember(policy) { mutableStateOf(policy.movie_rating) }
    var series by remember(policy) { mutableStateOf(policy.series_rating) }
    var unrated by remember(policy) { mutableStateOf(policy.allow_unrated) }
    InputAlertDialog(onDismissRequest = { if (!busy) dismiss() }, textScrolls = true, title = { Text("Maturity limit") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Titles above this rating are hidden for this profile", color = Palette.secondary)
            if (policy.ratings.movie.isNotEmpty())
                RatingChoices("Movies up to", policy.ratings.movie, movie, !busy) { movie = it }
            if (policy.ratings.series.isNotEmpty())
                RatingChoices("Series up to", policy.ratings.series, series, !busy) { series = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow titles with no rating")
                    Text("Unrated titles and titles whose ratings disagree stay hidden unless you allow them.",
                        color = Palette.secondary, style = MaterialTheme.typography.bodySmall)
                }
                Switch(unrated, { unrated = it }, enabled = !busy)
            }
            FormFailure(failure)
        } },
        confirmButton = { TextButton({ if (!busy) save(movie, series, unrated) }, enabled = !busy) { FormSaveLabel(pending, "Save") } },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancel") } })
}

@Composable
internal fun HouseholdPinDialog(title: String, busy: Boolean, failure: String?, dismiss: () -> Unit, submit: (String) -> Unit,
    note: String = "Enter the household PIN to change this profile.") {
    var pin by remember { mutableStateOf("") }
    InputAlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(note, color = Palette.secondary)
            ProfilePinField("Household PIN", pin, { pin = it }, !busy)
            FormFailure(failure)
        } },
        confirmButton = { TextButton({ if (!busy && pin.length in 4..8) submit(pin) }, enabled = !busy && pin.length in 4..8) {
            Text("Continue")
        } },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancel") } })
}
