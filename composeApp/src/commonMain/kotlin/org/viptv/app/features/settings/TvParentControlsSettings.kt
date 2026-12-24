package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lock
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.TvFocusColumn
import org.viptv.app.connection.*
import org.viptv.app.components.ListPageState
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.state.PARENT_PIN_TARGET
import org.viptv.app.state.kidsPolicyTarget
import org.viptv.app.state.leavePinTarget
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette

@Composable
internal fun TvParentControlsSettings(snapshot: ProfileManagement?, controls: Map<String, ParentProfileControls>,
    busy: Boolean, error: String?, notice: String?, saved: Long, load: () -> Unit, unlock: (String) -> Unit,
    pin: (String, String) -> Unit, policy: (String, KidsPolicy) -> Unit, leavePin: (String, String, String) -> Unit,
    titles: (String) -> Unit, first: FocusRequester, sidebar: FocusRequester, scale: Float) {
    var pinMode by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ServerProfile?>(null) }
    var leavePinFor by remember { mutableStateOf<ServerProfile?>(null) }
    LaunchedEffect(Unit) { load() }
    LaunchedEffect(saved) { pinMode = null; editing = null; leavePinFor = null }
    // The page also re-enters composition when the approved-titles page closes, and that removal drops focus.
    val standIn = rememberTvStandIn(when {
        snapshot != null -> ListPageState.Content
        error != null && !busy -> ListPageState.Failed
        else -> ListPageState.Loading
    }, placeholder = first) { first.claim() }
    LaunchedEffect(snapshot != null) {
        if (snapshot != null && !standIn.movedAway) { withFrameNanos { }; runCatching { first.requestFocus() } }
    }
    TvFocusColumn(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            TvSettingsHeading("Parental controls", scale,
                "The household PIN is required to leave a restricted profile or manage settings from it.")
            if (busy && snapshot != null) Text("Saving…", color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
            error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp) }
            notice?.let { Text(it, color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp) }
            val current = snapshot
            if (current == null) {
                Box(standIn.watch()) {
                    TvSettingsRow(if (busy) "Loading parental controls…" else "Retry parental controls", scale = scale,
                        requester = first, left = sidebar, leading = Lucide.Lock, pending = busy) { if (!busy) load() }
                }
            } else if (current.parent.restricted && !current.parent.unlocked) {
                TvSettingsRow("Unlock parental controls", subtitle = "Enter the parent PIN to manage this household.",
                    scale = scale, requester = first, left = sidebar, leading = Lucide.Lock) { pinMode = "unlock" }
            } else {
                TvSettingsRow(if (current.parent.pin_configured) "Change parent PIN" else "Set parent PIN",
                    subtitle = if (current.parent.pin_configured) "A parent PIN is set."
                    else "Set a PIN before enabling kids restrictions.",
                    scale = scale, requester = first, left = sidebar, leading = Lucide.Lock) { pinMode = "save" }
                if (current.parent.pin_configured && current.profiles.none { it.kids })
                    TvSettingsRow("Remove parent PIN", subtitle = "Kids restrictions are off for every profile.",
                        scale = scale, left = sidebar) { pinMode = "remove" }
                if (current.profiles.any { it.kids })
                    Text("Turn off kids restrictions on all profiles before removing the PIN.",
                        color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)
                Spacer(Modifier.height(12.dp * scale))
                Text("Profile restrictions", color = Palette.text, fontSize = (30 * scale).sp, lineHeight = (38 * scale).sp)
                current.profiles.forEach { profile ->
                    val profileControls = controls[profile.id]
                    TvSettingsRow(profile.name, subtitle = kidsSummary(profile, profileControls?.policy),
                        scale = scale, left = sidebar, value = "Edit") {
                        if (profileControls?.policy == null) load() else editing = profile
                    }
                    if (profile.kids) TvSettingsRow("Approved and blocked titles",
                        subtitle = "Allow or block individual titles for ${profile.name}.",
                        scale = scale, left = sidebar) { titles(profile.id) }
                    if (current.profilePinAvailable) TvSettingsRow(
                        if (profileControls?.leavePin != false) "Change leave PIN" else "Set leave PIN",
                        subtitle = leavePinSummary(profileControls?.leavePin),
                        scale = scale, left = sidebar) { leavePinFor = profile }
                }
            }
        }
    }
    val mutations = LocalPendingMutation.current
    val pinTarget = preferenceTarget(PARENT_PIN_TARGET)
    pinMode?.let { mode -> TvParentPinDialog(mode, snapshot?.parent?.pin_configured == true, busy, mutations.failure(pinTarget) ?: error,
        dismiss = { if (!busy) pinMode = null }, submit = { current, next -> if (mode == "unlock") unlock(current) else pin(current, next) },
        pending = mutations.isPending(pinTarget), scale = scale) }
    editing?.let { profile -> controls[profile.id]?.policy?.let { known ->
        val target = preferenceTarget(kidsPolicyTarget(profile.id))
        TvKidsPolicyDialog(profile, known,
            snapshot?.parent?.pin_configured == true, busy, mutations.failure(target) ?: error,
            dismiss = { if (!busy) editing = null }, save = { policy(profile.id, it) }, pending = mutations.isPending(target), scale = scale)
    } }
    leavePinFor?.let { profile ->
        val target = preferenceTarget(leavePinTarget(profile.id))
        TvLeavePinDialog(profile.name, controls[profile.id]?.leavePin != false, busy, mutations.failure(target) ?: error,
            dismiss = { if (!busy) leavePinFor = null }, submit = { current, next -> leavePin(profile.id, current, next) },
            pending = mutations.isPending(target), scale = scale)
    }
}
