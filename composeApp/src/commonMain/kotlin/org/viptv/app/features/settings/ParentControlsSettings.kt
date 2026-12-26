package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.pageBottomClearance
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.*
import org.viptv.app.state.MutationKind
import org.viptv.app.state.PARENT_PIN_TARGET
import org.viptv.app.state.kidsPolicyTarget
import org.viptv.app.state.leavePinTarget
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette
import org.viptv.app.components.Button
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.TextButton

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ParentControlsSettings(snapshot: ProfileManagement?, controls: Map<String, ParentProfileControls>,
    busy: Boolean, error: String?, notice: String?, saved: Long, load: () -> Unit, unlock: (String) -> Unit,
    policy: (String, KidsPolicy) -> Unit, leavePin: (String, String, String) -> Unit,
    titles: (String) -> Unit, openHouseholdPin: (() -> Unit)? = null, compact: Boolean = false,
    asked: Set<String> = emptySet(), ask: (String) -> Unit = {}) {
    var unlocking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ServerProfile?>(null) }
    var leavePinFor by remember { mutableStateOf<ServerProfile?>(null) }
    val loading = readsParentControls(busy, load)
    LaunchedEffect(saved) { unlocking = false; editing = null; leavePinFor = null }
    org.viptv.app.components.TvFocusScroll(horizontal = false, contentPadding = settingsPanePadding(compact)) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (!compact) SettingsPaneTitle("Parental controls")
        Text("The household PIN is required to leave a restricted profile or manage settings from it. Each profile has its own age limit.", color = Palette.secondary)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
            Text(it, color = Palette.danger)
            if (snapshot != null) OutlinedButton(load, enabled = !busy) { Text("Refresh controls") }
        }
        notice?.let { Text(it, color = Palette.secondary) }
        if (snapshot == null) {
            if (!busy) OutlinedButton(load) { Text("Retry parental controls") }
        } else if (snapshot.parent.restricted && !snapshot.parent.unlocked) {
            Text("Enter the parent PIN to manage this household.", color = Palette.secondary)
            Button({ unlocking = true }, enabled = !busy && snapshot.parent.pin_configured) { Text("Unlock parental controls") }
        } else {
            if (openHouseholdPin != null) TextButton(openHouseholdPin, enabled = !busy) { Text("Household PIN in Account") }
            Text("Profile restrictions", style = MaterialTheme.typography.titleLarge)
            snapshot.profiles.forEach { profile ->
                val current = controls[profile.id]
                val reading = loading || profile.id in asked
                val unread = (current?.policy == null || snapshot.profilePinAvailable && current.leavePin == null) &&
                    (current != null || !loading && error == null)
                Surface(shape = MaterialTheme.shapes.medium, color = Palette.surface) {
                    val spare = if (compact && profile.kids && current?.policy == null) LocalTextStyle.current.lineHeight else 0.sp
                    Column(Modifier.fillMaxWidth().keepsHeightOnceRead(unread, spare).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(profile.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (unread) TextButton({ ask(profile.id) }, Modifier.offset(x = 12.dp).takesNoHeight(), enabled = !reading) {
                                FormSaveLabel(reading, LOAD_RETRY, "Loading…")
                            }
                        }
                        Text(kidsSummary(profile, current?.policy, reading), Modifier.keepsHeightOnceRead(unread), color = Palette.secondary)
                        if (snapshot.profilePinAvailable) Text(leavePinSummary(current?.leavePin, reading), color = Palette.secondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ editing = profile }, enabled = !busy && current?.policy != null) { Text("Edit restrictions") }
                            if (snapshot.profilePinAvailable) TextButton({ leavePinFor = profile }, enabled = !busy && current?.leavePin != null) {
                                Text(if (current?.leavePin != false) "Change leave PIN" else "Set leave PIN")
                            }
                            if (profile.kids) TextButton({ titles(profile.id) }, enabled = !busy) { Text("Approved and blocked titles") }
                        }
                    }
                }
            }
        }
    } }
    val mutations = LocalPendingMutation.current
    val pinTarget = preferenceTarget(PARENT_PIN_TARGET)
    if (unlocking) ParentPinDialog("unlock", snapshot?.parent?.pin_configured == true, busy,
        mutations.failure(pinTarget) ?: error,
        dismiss = { if (!busy) unlocking = false }, submit = { current, _ -> unlock(current) },
        pending = mutations.isPending(pinTarget))
    editing?.let { profile -> controls[profile.id]?.policy?.let { known ->
        val target = preferenceTarget(kidsPolicyTarget(profile.id))
        KidsPolicyDialog(profile, known,
            snapshot?.parent?.pin_configured == true, busy, mutations.failure(target) ?: error,
            dismiss = { if (!busy) editing = null }, save = { policy(profile.id, it) },
            pending = mutations.isPending(target))
    } }
    leavePinFor?.let { profile ->
        val target = preferenceTarget(leavePinTarget(profile.id))
        LeavePinDialog(profile.name, controls[profile.id]?.leavePin != false, busy, mutations.failure(target) ?: error,
            dismiss = { if (!busy) leavePinFor = null }, submit = { current, next -> leavePin(profile.id, current, next) },
            pending = mutations.isPending(target))
    }
}

@Composable
internal fun readsParentControls(busy: Boolean, load: () -> Unit): Boolean {
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { load(); asked = true }
    return !asked || busy && !LocalPendingMutation.current.pending.running(MutationKind.Preference)
}

private class KeptHeight { var width = 0; var height = 0 }

@Composable
private fun Modifier.keepsHeightOnceRead(unread: Boolean, spare: TextUnit = 0.sp): Modifier {
    val kept = remember { KeptHeight() }
    return layout { measurable, constraints ->
        if (kept.width != constraints.maxWidth) { kept.width = constraints.maxWidth; kept.height = 0 }
        val placeable = measurable.measure(constraints)
        if (unread) kept.height = maxOf(kept.height, placeable.height + spare.roundToPx())
        layout(placeable.width, constraints.constrainHeight(maxOf(placeable.height, kept.height))) { placeable.place(0, 0) }
    }
}

private fun Modifier.takesNoHeight() = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    layout(placeable.width, 0) { placeable.place(0, -placeable.height / 2) }
}

internal fun kidsSummary(profile: ServerProfile, policy: KidsPolicy?, loading: Boolean): String {
    if (!profile.kids) return if (policy == null && !loading) "Kids restrictions off · limits unavailable" else "Kids restrictions off"
    val known = policy ?: return if (loading) "Kids profile · loading limits…" else "Kids profile · limits unavailable"
    val movies = known.movie_rating?.let { "movies $it" }
    val series = known.series_rating?.let { "series $it" }
    return when {
        movies != null && series != null -> "Kids profile · $movies · $series"
        movies != null -> "Kids profile · $movies · other titles up to age ${known.max_age}"
        series != null -> "Kids profile · $series · other titles up to age ${known.max_age}"
        else -> "Kids profile · up to age ${known.max_age}"
    }
}

internal fun leavePinSummary(configured: Boolean?, loading: Boolean): String = when (configured) {
    true -> "Leave PIN set"
    false -> "No leave PIN"
    null -> if (loading) "Loading leave PIN status…" else "Leave PIN status unavailable"
}
