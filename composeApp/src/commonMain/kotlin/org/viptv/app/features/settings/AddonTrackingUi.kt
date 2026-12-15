package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.Button
import org.viptv.app.components.Checkbox
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.pointerToggleable
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.connection.AddonTrackingState
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.state.ADDON_TRACKING_FAILURE
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.IntegrationConnection

internal const val WATCH_ACTIVITY_HEADING = "Watch activity"
internal const val WATCH_ACTIVITY_CHECKBOX_LABEL = "Allow this add-on to receive what this profile watches"
internal const val WATCH_ACTIVITY_INSTALL_HINT = "Allow watch activity first to install this add-on."
internal const val WATCH_ACTIVITY_KIDS_NOTE = "Watch activity isn't shared from kids profiles."
internal const val WATCH_ACTIVITY_OVERLAP_OPT_IN = "Send watch activity to this add-on as well"
internal const val WATCH_ACTIVITY_UPGRADE_NEW = "This add-on now asks to receive your watch activity."
internal const val WATCH_ACTIVITY_UPGRADE_EXPANDED = "This add-on now asks to receive more of your watch activity."

internal fun watchActivityInstallExplanation(addonName: String) =
    "VIPTV sends this profile's playback and My List activity to $addonName. It is a third-party service."

internal fun watchActivityDetailsNote(addonName: String) =
    "Sends this profile's playback and My List activity to $addonName."

internal fun watchActivityOverlapTitle(providerName: String) =
    "$providerName is already linked for this profile."

internal fun watchActivityOverlapBody(providerName: String) =
    "This add-on and your linked $providerName account would both receive your watch activity and could record it twice. Watch activity for this add-on stays off unless you turn it on."

internal fun watchActivityOverlapActiveReminder(providerName: String) =
    "$providerName is also linked for this profile. The same activity is sent to both."

@Composable
internal fun AddonTrackingBadge(
    status: AddonTrackingStatus,
    modifier: Modifier = Modifier,
    television: Boolean = false,
    scale: Float = 1f,
) {
    val label = status.statusLabel() ?: return
    AddonTrackingBadgeLabel(
        label = label,
        active = status.state == AddonTrackingState.Active,
        modifier = modifier,
        television = television,
        scale = scale,
    )
}

@Composable
internal fun AddonTrackingBadgeLabel(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    television: Boolean = false,
    scale: Float = 1f,
) {
    val shape = RoundedCornerShape(50)
    val base = if (active) {
        modifier.background(Palette.raised, shape)
    } else {
        modifier.border((if (television) 1.dp * scale else 1.dp), Palette.text.copy(alpha = 0.14f), shape)
    }
    Box(
        base
            .heightIn(min = if (television) 32.dp * scale else 24.dp)
            .padding(
                horizontal = if (television) 14.dp * scale else 8.dp,
                vertical = if (television) 5.dp * scale else 3.dp,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            color = if (active) Palette.text else Palette.secondary,
            fontSize = if (television) (18 * scale).sp else 12.sp,
            lineHeight = if (television) (22 * scale).sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
internal fun AddonTrackingInstallBlock(
    preview: AddonInstallPreview,
    allowChecked: Boolean,
    onAllowChange: (Boolean) -> Unit,
    overlapChecked: Boolean,
    onOverlapChange: (Boolean) -> Unit,
    enabled: Boolean,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Palette.text.copy(alpha = 0.14f), shape)
            .background(Palette.surface, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            WATCH_ACTIVITY_HEADING,
            Modifier.semantics { heading() },
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (preview.kids || !preview.canInstall) {
            Text(
                WATCH_ACTIVITY_KIDS_NOTE,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Palette.secondary,
            )
            return
        }
        TrackingCheckboxRow(
            label = WATCH_ACTIVITY_CHECKBOX_LABEL,
            supporting = watchActivityInstallExplanation(preview.name),
            checked = allowChecked,
            enabled = enabled,
            onChange = onAllowChange,
        )
        if (preview.overlap.linked) {
            val provider = preview.providerLabel
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Palette.raised, RoundedCornerShape(10.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    watchActivityOverlapTitle(provider),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    watchActivityOverlapBody(provider),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = Palette.secondary,
                )
            }
            TrackingCheckboxRow(
                label = WATCH_ACTIVITY_OVERLAP_OPT_IN,
                supporting = null,
                checked = overlapChecked,
                enabled = enabled,
                onChange = onOverlapChange,
            )
        }
        if (!allowChecked) {
            Text(
                WATCH_ACTIVITY_INSTALL_HINT,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Palette.secondary,
            )
        }
    }
}

@Composable
private fun TrackingCheckboxRow(
    label: String,
    supporting: String?,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .pointerToggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange, shape = shape)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked, null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
            supporting?.let {
                Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
            }
        }
    }
}

@Composable
internal fun AddonDetailsOverlay(
    addon: IntegrationConnection,
    tracking: AddonTrackingStatus,
    sheet: Boolean,
    busy: Boolean,
    trackingPending: Boolean,
    trackingFailure: String?,
    manageable: Boolean,
    profileChangesAvailable: Boolean,
    configurable: Boolean,
    setTrackingConsent: (Boolean?, Boolean?) -> Unit,
    retryTrackingConsent: () -> Unit,
    reconfigure: () -> Unit,
    remove: () -> Unit,
    dismiss: () -> Unit,
) {
    var reconsentChecked by remember(addon.id, tracking.scopeFingerprint, tracking.state) { mutableStateOf(false) }
    var reconsentOverlapChecked by remember(addon.id, tracking.scopeFingerprint, tracking.state) { mutableStateOf(false) }
    val body: @Composable ColumnScope.() -> Unit = {
        val summary = if (!addon.enabled) "Disabled for this account" else addon.providesSummary()
        Text(summary, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
        HorizontalDivider(color = Palette.text.copy(alpha = 0.08f))
        Text(
            WATCH_ACTIVITY_HEADING,
            Modifier.semantics { heading() },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        AddonTrackingBadge(tracking)
        when {
            tracking.kids || tracking.state == AddonTrackingState.KidsBlocked -> {
                Text(WATCH_ACTIVITY_KIDS_NOTE, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
            }
            tracking.state == AddonTrackingState.NeedsReconsent -> {
                val upgradeText = if (tracking.newlyAddedTracking) WATCH_ACTIVITY_UPGRADE_NEW else WATCH_ACTIVITY_UPGRADE_EXPANDED
                val actionLabel = if (tracking.newlyAddedTracking) "Allow watch activity" else "Allow again"
                Text(upgradeText, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
                if (tracking.overlap.linked) {
                    OverlapWarningBox(tracking.providerLabel)
                }
                if (profileChangesAvailable) {
                    TrackingCheckboxRow(
                        label = WATCH_ACTIVITY_CHECKBOX_LABEL,
                        supporting = watchActivityInstallExplanation(addon.name),
                        checked = reconsentChecked,
                        enabled = !busy && !trackingPending,
                        onChange = { reconsentChecked = it },
                    )
                    if (tracking.overlap.linked) {
                        TrackingCheckboxRow(
                            label = WATCH_ACTIVITY_OVERLAP_OPT_IN,
                            supporting = null,
                            checked = reconsentOverlapChecked,
                            enabled = !busy && !trackingPending,
                            onChange = { reconsentOverlapChecked = it },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                setTrackingConsent(
                                    true,
                                    if (tracking.overlap.linked) reconsentOverlapChecked else null,
                                )
                            },
                            enabled = reconsentChecked && !busy && !trackingPending,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background),
                        ) {
                            if (trackingPending) {
                                MutationSpinner(16.dp, color = Palette.background)
                                Spacer(Modifier.width(8.dp))
                                Text("Saving\u2026")
                            } else {
                                Text(actionLabel)
                            }
                        }
                        TextButton(onClick = dismiss, enabled = !trackingPending) {
                            Text("Cancel")
                        }
                    }
                }
            }
            tracking.overlap.linked -> {
                val provider = tracking.providerLabel
                if (!tracking.overlap.optIn) {
                    OverlapWarningBox(provider)
                } else {
                    Text(
                        watchActivityOverlapActiveReminder(provider),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = Palette.secondary,
                    )
                }
                if (profileChangesAvailable) {
                    TrackingSwitchRow(
                        label = WATCH_ACTIVITY_OVERLAP_OPT_IN,
                        note = null,
                        checked = tracking.overlap.optIn,
                        enabled = !busy && !trackingPending && tracking.state != AddonTrackingState.ProfileDisabled,
                        pending = trackingPending,
                        onToggle = { enabled ->
                            if (enabled) setTrackingConsent(true, true)
                            else setTrackingConsent(null, false)
                        },
                    )
                }
            }
            else -> {
                if (profileChangesAvailable) {
                    TrackingSwitchRow(
                        label = WATCH_ACTIVITY_CHECKBOX_LABEL,
                        note = watchActivityDetailsNote(addon.name),
                        checked = tracking.consented,
                        enabled = !busy && !trackingPending && tracking.state != AddonTrackingState.ProfileDisabled,
                        pending = trackingPending,
                        onToggle = { enabled -> setTrackingConsent(enabled, null) },
                    )
                } else {
                    Text(
                        watchActivityDetailsNote(addon.name),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = Palette.secondary,
                    )
                }
            }
        }
        trackingFailure?.let {
            TrackingInlineError(retry = retryTrackingConsent, enabled = !busy && !trackingPending)
        }
        if (manageable) {
            HorizontalDivider(color = Palette.text.copy(alpha = 0.08f))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (configurable) {
                    TextButton(onClick = reconfigure, enabled = !busy && !trackingPending) {
                        Text("Reconfigure", color = Palette.secondary)
                    }
                }
                TextButton(onClick = remove, enabled = !busy && !trackingPending) {
                    Text("Remove", color = Palette.danger)
                }
            }
        }
    }

    if (sheet) {
        PhoneSheet(
            visible = true,
            title = addon.name,
            dismiss = dismiss,
            touch = !LocalPointerHover.current,
            closeEnabled = !trackingPending,
            closeLabel = "Close ${addon.name}",
            dragEnabled = !trackingPending,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = body,
            )
        }
    } else {
        AlertDialog(
            onDismissRequest = { if (!trackingPending) dismiss() },
            containerColor = Palette.surface,
            modifier = Modifier.width(460.dp),
            title = { Text(addon.name) },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = body,
                )
            },
            confirmButton = {
                TextButton(onClick = dismiss, enabled = !trackingPending) {
                    Text("Close")
                }
            },
        )
    }
}

@Composable
private fun OverlapWarningBox(provider: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Palette.raised, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            watchActivityOverlapTitle(provider),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            watchActivityOverlapBody(provider),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = Palette.secondary,
        )
    }
}

@Composable
private fun TrackingSwitchRow(
    label: String,
    note: String?,
    checked: Boolean,
    enabled: Boolean,
    pending: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
            note?.let { Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary) }
        }
        if (pending) MutationSpinner(18.dp, color = Palette.secondary)
        Switch(
            checked = checked,
            onCheckedChange = onToggle,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent, checkedThumbColor = Palette.background),
            modifier = Modifier.semantics {
                contentDescription = label
                note?.let { stateDescription = it }
            },
        )
    }
}

@Composable
private fun TrackingInlineError(retry: () -> Unit, enabled: Boolean) {
    Row(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            ADDON_TRACKING_FAILURE,
            Modifier.weight(1f),
            color = Palette.danger,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        TextButton(onClick = retry, enabled = enabled) {
            Text("Try again")
        }
    }
}
