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
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.retryState
import org.viptv.app.state.PARENT_PIN_TARGET
import org.viptv.app.state.kidsPolicyTarget
import org.viptv.app.state.leavePinTarget
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette

@Composable
internal fun TvParentControlsSettings(snapshot: ProfileManagement?, controls: Map<String, ParentProfileControls>,
    busy: Boolean, error: String?, notice: String?, saved: Long, load: () -> Unit, unlock: (String) -> Unit,
    pin: (String, String) -> Unit, policy: (String, KidsPolicy) -> Unit, leavePin: (String, String, String) -> Unit,
    titles: (String) -> Unit, first: FocusRequester, sidebar: FocusRequester, scale: Float,
    asked: Set<String> = emptySet(), ask: (String) -> Unit = {}) {
    val mutations = LocalPendingMutation.current
    val writes = listOf(PARENT_PIN_TARGET) + snapshot?.profiles.orEmpty().flatMap { listOf(kidsPolicyTarget(it.id), leavePinTarget(it.id)) }
    val saving = writes.any { mutations.isPending(preferenceTarget(it)) }
    var pinMode by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ServerProfile?>(null) }
    var leavePinFor by remember { mutableStateOf<ServerProfile?>(null) }
    val loading = readsParentControls(busy, load)
    LaunchedEffect(saved) { pinMode = null; editing = null; leavePinFor = null }
    val retryRow = remember { FocusRequester() }
    val standIn = rememberTvStandIn(retryState(error != null || snapshot == null, loading),
        placeholder = if (snapshot == null) first else retryRow) { first.claim() }
    // The page also re-enters composition when the approved-titles page closes, and that removal drops focus.
    LaunchedEffect(snapshot != null) {
        if (snapshot != null && !standIn.movedAway && !standIn.retrying) { withFrameNanos { }; runCatching { first.requestFocus() } }
    }
    TvFocusColumn(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            TvSettingsHeading("Parental controls", scale,
                "The household PIN is required to leave a restricted profile or manage settings from it.")
            if ((busy || saving) && snapshot != null && !standIn.waiting) Text(if (saving) "Saving…" else "Loading parental controls…",
                color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
            error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp) }
            notice?.let { Text(it, color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp) }
            if (snapshot == null || error != null || standIn.waiting) Box(standIn.watch()) {
                TvSettingsRow(if (loading) "Loading parental controls…" else "Retry parental controls", scale = scale,
                    requester = if (snapshot == null) first else retryRow, left = sidebar,
                    leading = Lucide.Lock.takeIf { snapshot == null }, pending = loading) { if (!busy) load() }
            }
            val current = snapshot
            if (current != null && current.parent.restricted && !current.parent.unlocked) {
                TvSettingsRow("Unlock parental controls", subtitle = "Enter the parent PIN to manage this household.",
                    scale = scale, requester = first, left = sidebar, leading = Lucide.Lock) { pinMode = "unlock" }
            } else if (current != null) {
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
                    val asking = profile.id in asked
                    TvSettingsRow(profile.name, subtitle = kidsSummary(profile, profileControls?.policy, loading || asking),
                        scale = scale, left = sidebar, value = if (profileControls?.policy == null && !loading) LOAD_RETRY else "Edit",
                        pending = asking && profileControls?.policy == null) {
                        if (profileControls?.policy != null) editing = profile else if (!loading) ask(profile.id)
                    }
                    if (profile.kids) TvSettingsRow("Approved and blocked titles",
                        subtitle = "Allow or block individual titles for ${profile.name}.",
                        scale = scale, left = sidebar) { titles(profile.id) }
                    if (current.profilePinAvailable) TvSettingsRow(
                        if (profileControls?.leavePin != false) "Change leave PIN" else "Set leave PIN",
                        subtitle = leavePinSummary(profileControls?.leavePin, loading || asking),
                        scale = scale, left = sidebar, value = LOAD_RETRY.takeIf { profileControls?.leavePin == null && !loading },
                        pending = asking && profileControls?.leavePin == null) {
                        if (profileControls?.leavePin != null) leavePinFor = profile else if (!loading) ask(profile.id)
                    }
                }
            }
        }
    }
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
