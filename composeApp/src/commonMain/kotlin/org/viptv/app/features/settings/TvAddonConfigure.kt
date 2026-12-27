package org.viptv.app.features.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.connection.AddonTrackingState
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.state.ADDON_CONFIGURE_FAILURE
import org.viptv.app.state.ADDON_ORDER_TARGET
import org.viptv.app.state.AddonConfigureRequest
import org.viptv.app.state.addonTarget
import org.viptv.app.state.addonTrackingTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.IntegrationConnection

internal fun tvTrackingActionLabel(tracking: AddonTrackingStatus, pending: Boolean): String? {
    if (!tracking.tracking || tracking.kids) return null
    if (pending) return "Saving\u2026"
    return when (tracking.state) {
        AddonTrackingState.Active -> "Turn off watch activity"
        AddonTrackingState.NotSharing -> "Allow watch activity"
        AddonTrackingState.NeedsReconsent -> "Allow again"
        AddonTrackingState.NativeOverlapPaused -> "Allow watch activity anyway"
        AddonTrackingState.KidsBlocked, AddonTrackingState.ProfileDisabled, null -> null
    }
}

// OK on a TV add-on row toggles the switch, so its other actions live on a hold.
@Composable
internal fun TvAddonManageDialog(
    addon: IntegrationConnection,
    enabled: Boolean,
    configurable: Boolean,
    busy: Boolean,
    scale: Float,
    toggle: (Boolean) -> Unit,
    reconfigure: () -> Unit,
    remove: () -> Unit,
    dismiss: () -> Unit,
    reorderable: Boolean = false,
    moveUp: (() -> Unit)? = null,
    moveDown: (() -> Unit)? = null,
    tracking: AddonTrackingStatus? = null,
    manageable: Boolean = true,
    profileChanges: Boolean = true,
    setTrackingConsent: ((Boolean?, Boolean?) -> Unit)? = null,
    retryTrackingConsent: (() -> Unit)? = null,
) {
    val mutations = LocalPendingMutation.current
    val trackingTarget = addonTrackingTarget(addon.id)
    val trackingPending = mutations.isPending(trackingTarget)
    val trackingFailure = mutations.failure(trackingTarget)
    val activeTracking = tracking?.takeIf { it.tracking }
    val trackingActionLabel = activeTracking
        ?.takeIf { profileChanges && setTrackingConsent != null }
        ?.let { tvTrackingActionLabel(it, trackingPending) }
    val hasTrackingAction = trackingActionLabel != null
    val hasRetryAction = activeTracking != null && mutations.canRetry(trackingTarget) && profileChanges &&
        (retryTrackingConsent != null || setTrackingConsent != null)
    val showToggle = profileChanges
    val showConfigure = manageable && configurable
    val showRemove = manageable

    val stopCount = (if (showToggle) 1 else 0) +
        (if (hasTrackingAction) 1 else 0) +
        (if (reorderable) 2 else 0) +
        (if (showConfigure) 1 else 0) +
        (if (showRemove) 1 else 0) +
        1
    // Kept apart from the counted stops: they are new objects when their number changes, and forget where the remote is.
    val again = rememberTvDialogStop()
    val counted = rememberTvDialogStops(stopCount)
    val stops = if (hasRetryAction) counted.toMutableList().apply { add(listOf(showToggle, hasTrackingAction).count { it }, again) } else counted
    var cursor = 0
    val toggleStop = if (showToggle) stops[cursor++] else null
    val trackingStop = if (hasTrackingAction) stops[cursor++] else null
    val retryStop = if (hasRetryAction) stops[cursor++] else null
    val upStop = if (reorderable) stops[cursor++] else null
    val downStop = if (reorderable) stops[cursor++] else null
    val configureStop = if (showConfigure) stops[cursor++] else null
    val removeStop = if (showRemove) stops[cursor++] else null
    val dismissStop = stops[cursor]
    val first = stops.first()

    val other = { stop: TvDialogStop -> if (stop === upStop) downStop else upStop }
    var pressed by remember { mutableStateOf<TvDialogStop?>(null) }
    LaunchedEffect(moveUp == null, moveDown == null) {
        val spent = upStop.takeIf { moveUp == null && it?.focused == true } ?: downStop.takeIf { moveDown == null && it?.focused == true }
        if (spent != null) other(spent)?.focus()
    }
    val orderFailure = mutations.failure(ADDON_ORDER_TARGET)
    LaunchedEffect(orderFailure) {
        val undone = pressed.takeIf { orderFailure != null } ?: return@LaunchedEffect
        if (other(undone)?.focused == true) undone.focus()
        pressed = null
    }

    TvDialogPanel(scale, "Manage ${addon.name}", stops, first, { if (!trackingPending) dismiss() }, actions = {
        if (toggleStop != null) {
            TvDialogAction(scale, if (enabled) "Disable" else "Enable", toggleStop, enabled = !busy && !trackingPending) { toggle(!enabled) }
        }
        if (trackingStop != null && trackingActionLabel != null && activeTracking != null) {
            TvDialogAction(scale, trackingActionLabel, trackingStop, enabled = !busy && !trackingPending) {
                when (activeTracking.state) {
                    AddonTrackingState.Active -> {
                        if (activeTracking.overlap.linked) setTrackingConsent?.invoke(null, false)
                        else setTrackingConsent?.invoke(false, null)
                    }
                    AddonTrackingState.NotSharing -> setTrackingConsent?.invoke(true, null)
                    AddonTrackingState.NeedsReconsent -> setTrackingConsent?.invoke(true, if (activeTracking.overlap.linked) true else null)
                    AddonTrackingState.NativeOverlapPaused -> setTrackingConsent?.invoke(true, true)
                    else -> Unit
                }
            }
        }
        if (retryStop != null) {
            TvDialogAction(scale, "Retry", retryStop, enabled = !busy && !trackingPending) {
                (trackingStop ?: first).focus()
                retryTrackingConsent?.invoke() ?: mutations.retry(trackingTarget)
            }
        }
        if (reorderable) {
            TvDialogAction(scale, "Move up", upStop, enabled = moveUp != null && !trackingPending) { pressed = upStop; moveUp?.invoke() }
            TvDialogAction(scale, "Move down", downStop, enabled = moveDown != null && !trackingPending) { pressed = downStop; moveDown?.invoke() }
        }
        if (configureStop != null) TvDialogAction(scale, "Reconfigure", configureStop, enabled = !busy && !trackingPending) { reconfigure() }
        if (removeStop != null) TvDialogAction(scale, "Remove add-on", removeStop, danger = true, enabled = !busy && !trackingPending) { remove() }
        TvDialogAction(scale, "Cancel", dismissStop, enabled = !trackingPending) { dismiss() }
    }) {
        Text(
            addon.providesSummary().ifBlank { "This add-on is installed for this account." },
            color = Palette.secondary,
            fontSize = (26 * scale).sp,
            lineHeight = (38 * scale).sp,
        )
        if (activeTracking != null) {
            Spacer(Modifier.height((20 * scale).dp))
            Text(
                WATCH_ACTIVITY_HEADING,
                Modifier.semantics { heading() },
                color = Palette.text,
                fontSize = (26 * scale).sp,
                lineHeight = (32 * scale).sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height((10 * scale).dp))
            AddonTrackingBadge(activeTracking, television = true, scale = scale)
            Spacer(Modifier.height((12 * scale).dp))
            when {
                activeTracking.kids || activeTracking.state == AddonTrackingState.KidsBlocked -> {
                    Text(
                        WATCH_ACTIVITY_KIDS_NOTE,
                        color = Palette.secondary,
                        fontSize = (22 * scale).sp,
                        lineHeight = (32 * scale).sp,
                    )
                }
                activeTracking.state == AddonTrackingState.NeedsReconsent -> {
                    Text(
                        if (activeTracking.newlyAddedTracking) WATCH_ACTIVITY_UPGRADE_NEW else WATCH_ACTIVITY_UPGRADE_EXPANDED,
                        color = Palette.secondary,
                        fontSize = (22 * scale).sp,
                        lineHeight = (32 * scale).sp,
                    )
                    if (activeTracking.overlap.linked) {
                        Spacer(Modifier.height((10 * scale).dp))
                        TvOverlapWarningCopy(activeTracking.providerLabel, scale)
                    }
                }
                activeTracking.overlap.linked && !activeTracking.overlap.optIn -> {
                    TvOverlapWarningCopy(activeTracking.providerLabel, scale)
                }
                activeTracking.overlap.linked && activeTracking.overlap.optIn -> {
                    Text(
                        watchActivityOverlapActiveReminder(activeTracking.providerLabel),
                        color = Palette.secondary,
                        fontSize = (22 * scale).sp,
                        lineHeight = (32 * scale).sp,
                    )
                }
                else -> {
                    Text(
                        watchActivityDetailsNote(addon.name),
                        color = Palette.secondary,
                        fontSize = (22 * scale).sp,
                        lineHeight = (32 * scale).sp,
                    )
                }
            }
            if (trackingFailure != null) {
                Spacer(Modifier.height((12 * scale).dp))
                Text(
                    trackingFailure,
                    Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    color = Palette.danger,
                    fontSize = (22 * scale).sp,
                    lineHeight = (30 * scale).sp,
                )
            }
        }
        listOf(addonTarget(addon.id), ADDON_ORDER_TARGET).forEach { target ->
            MutationFailure(target, Modifier.padding(top = (16 * scale).dp), scale = scale * 1.7f, retry = false)
        }
    }
}

@Composable
internal fun TvOverlapWarningCopy(provider: String, scale: Float) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape((14 * scale).dp))
            .padding((18 * scale).dp),
        verticalArrangement = Arrangement.spacedBy((8 * scale).dp),
    ) {
        Text(
            watchActivityOverlapTitle(provider),
            color = Palette.text,
            fontSize = (22 * scale).sp,
            lineHeight = (30 * scale).sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            watchActivityOverlapBody(provider),
            color = Palette.secondary,
            fontSize = (20 * scale).sp,
            lineHeight = (28 * scale).sp,
        )
    }
}

@Composable
internal fun TvAddonRemoveDialog(addon: IntegrationConnection, local: Boolean, busy: Boolean, pending: Boolean, scale: Float,
    confirm: () -> Unit, dismiss: () -> Unit) {
    val stops = rememberTvDialogStops(2)
    val dismissStop = stops.first()
    val removeStop = stops.last()
    TvDialogPanel(scale, "Remove ${addon.name}?", stops, dismissStop, dismiss, actions = {
        TvDialogAction(scale, "Cancel", dismissStop, enabled = !busy) { dismiss() }
        TvDialogAction(scale, if (pending) "Removing\u2026" else "Remove", removeStop, danger = true, enabled = !pending, pending = pending) { confirm() }
    }) {
        Text(if (local) "Its catalogs leave this device." else "This removes the add-on from this account and its profiles.",
            color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
    }
}

@Composable
internal fun TvAddonConfigureDialog(request: AddonConfigureRequest, scale: Float, dismiss: () -> Unit, newCode: () -> Unit) {
    val stops = rememberTvDialogStops(2)
    val newStop = stops.first()
    val closeStop = stops.last()
    val link = request.link
    TvDialogPanel(scale, "Reconfigure ${request.name}", stops, if (link == null) closeStop else newStop, dismiss, actions = {
        if (link != null) TvDialogAction(scale, "New code", newStop) { newCode() }
        TvDialogAction(scale, "Close", closeStop) { dismiss() }
    }) {
        if (link == null) {
            Text(request.failure ?: "Getting the configure link\u2026", color = if (request.failure != null) Palette.danger else Palette.secondary,
                fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
        } else {
            Text("Scan this code with a phone or computer camera to change ${request.name}\u2019s settings.",
                color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
            Spacer(Modifier.height((28 * scale).dp))
            Box(Modifier.size((400 * scale).dp).background(Color.White, RoundedCornerShape((20 * scale).dp)), contentAlignment = Alignment.Center) {
                Image(rememberQrCodePainter(link) { this.scale = .88f }, "Configure QR code", Modifier.size((360 * scale).dp))
            }
            Spacer(Modifier.height((20 * scale).dp))
            Text(link, color = Palette.text, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height((8 * scale).dp))
            Text("This code expires in ${request.expiresInSeconds / 60} minutes.", color = Palette.secondary,
                fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        }
    }
}

internal fun addonConfigureFailureText(request: AddonConfigureRequest?): String? =
    request?.failure ?: request?.takeIf { it.link == null }?.let { ADDON_CONFIGURE_FAILURE }
