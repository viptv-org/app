package org.viptv.app.features.entry

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import org.viptv.app.components.AppTextField
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.features.settings.TvDialogAction
import org.viptv.app.features.settings.TvDialogField
import org.viptv.app.features.settings.TvDialogPanel
import org.viptv.app.features.settings.rememberTvDialogStop
import org.viptv.app.components.TextButton
import org.viptv.app.components.frameDelay
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette

internal const val OFFLINE_PROFILES = "Switching profiles needs a connection."
internal const val ASK_OWNER_FOR_PROFILES = "Ask the account owner to add profiles."
internal const val UnavailableProfileAlpha = .4f
private const val NOTE_EMPHASIS_MILLIS = 900L

@Composable
fun ProfilesScreen(
    profiles: List<Profile>, busy: Boolean, error: String?, local: Boolean, managing: Boolean, compact: Boolean, desktop: Boolean,
    select: (String) -> Unit, edit: (String) -> Unit, manage: () -> Unit, done: () -> Unit,
    create: (String) -> Unit, television: Boolean = false, back: (() -> Unit)? = null,
    offline: Boolean = false, current: String? = null, addProfile: (() -> Unit)? = null, askOwner: Boolean = false,
    changeServer: (() -> Unit)? = null,
) {
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val unavailable = if (offline) profiles.mapNotNullTo(HashSet()) { it.id.takeIf { id -> id != current } } else emptySet()
    val note = if (offline) OFFLINE_PROFILES else ASK_OWNER_FOR_PROFILES.takeIf { askOwner && !managing }
    var nudge by remember { mutableIntStateOf(0) }
    var emphasised by remember { mutableStateOf(false) }
    LaunchedEffect(nudge) { if (nudge > 0) { frameDelay(NOTE_EMPHASIS_MILLIS); emphasised = false } }
    val fade by animateColorAsState(if (emphasised) Palette.text else Palette.secondary, tween(400))
    val noteColor = if (emphasised) Palette.text else fade
    val choose: (String) -> Unit = { id -> if (id in unavailable) { emphasised = true; nudge++ } else select(id) }
    val manageable = local && !offline
    val managed = managing && !offline
    val canCreate = manageable && !askOwner
    val openAdd = addProfile ?: { adding = true }
    if (television) TvProfiles(profiles, busy, error, manageable, managed, choose, edit, manage, done, add = openAdd, unavailable = unavailable, note = note, noteColor = noteColor, canCreate = canCreate, changeServer = changeServer)
    else if (compact) MobileProfiles(profiles, busy, error, manageable, managed, choose, edit, manage, done, back = back, add = openAdd, unavailable = unavailable, note = note, noteColor = noteColor, changeServer = changeServer)
    else if (desktop) DesktopProfiles(profiles, busy, error, manageable, managed, choose, edit, manage, done, add = openAdd, unavailable = unavailable, note = note, noteColor = noteColor, changeServer = changeServer)
    else WideProfiles(profiles, busy, error, manageable, managed, choose, edit, manage, done, add = openAdd, unavailable = unavailable, note = note, noteColor = noteColor, changeServer = changeServer)
    if (adding && television) {
        val field = rememberTvDialogStop()
        val add = rememberTvDialogStop()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = maxWidth / 1920.dp
            TvDialogPanel(scale, "Add a profile", stops = listOf(field, add), focus = field, dismiss = { adding = false }, actions = {
                TvDialogAction(scale, "Cancel") { adding = false }
                TvDialogAction(scale, "Add", stop = add, enabled = name.isNotBlank() && !busy) { create(name); adding = false; name = "" }
            }) {
                TvDialogField("Name", name, scale, enabled = !busy, stop = field, change = { name = it })
            }
        }
    } else if (adding) {
        val nameFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { nameFocus.requestFocus() } }
        InputAlertDialog(onDismissRequest = { adding = false }, title = { Text("Add a profile") },
            text = { AppTextField(name, { name = it }, label = "Name", modifier = Modifier.focusRequester(nameFocus), onEscape = { adding = false }) },
            confirmButton = { TextButton(onClick = { create(name); adding = false; name = "" }, enabled = name.isNotBlank() && !busy) { Text("Add") } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } })
    }
}
