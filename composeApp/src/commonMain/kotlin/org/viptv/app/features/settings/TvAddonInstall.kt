package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Plus
import org.viptv.app.components.InputPopup
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvAction
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.readsInFull
import org.viptv.app.components.rememberFormSave
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.tileGlyphSize
import org.viptv.app.connection.AddonInstallConsent
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.state.ADDON_INSTALL_TARGET
import org.viptv.app.state.addonTarget
import org.viptv.app.theme.Palette

@Composable
internal fun TvAddonInstallConfirm(
    address: String,
    profileName: String?,
    local: Boolean,
    busy: Boolean,
    scale: Float,
    confirm: () -> Unit,
    cancel: () -> Unit,
    preview: AddonInstallPreview? = null,
    previewing: Boolean = false,
    previewError: String? = null,
    confirmWithConsent: ((AddonInstallConsent?) -> Unit)? = null,
) {
    val host = address.substringAfter("://").substringBefore('/').ifEmpty { address }
    val trackingPreview = preview?.takeIf { it.tracking }
    val form = rememberFormSave(addonTarget(ADDON_INSTALL_TARGET))
    val submit = { consent: AddonInstallConsent? -> form.sent(); confirmWithConsent?.invoke(consent) ?: confirm() }
    var allowChecked by remember(address, trackingPreview?.scopeFingerprint) { mutableStateOf(false) }
    var overlapChecked by remember(address, trackingPreview?.scopeFingerprint) { mutableStateOf(false) }

    if (trackingPreview != null) {
        val kidsBlocked = trackingPreview.kids || !trackingPreview.canInstall
        val showOverlap = !kidsBlocked && trackingPreview.overlap.linked
        val stopCount = (if (!kidsBlocked) 1 else 0) + (if (showOverlap) 1 else 0) + 2
        val stops = rememberTvDialogStops(stopCount)
        var cursor = 0
        val allowStop = if (!kidsBlocked) stops[cursor++] else null
        val overlapStop = if (showOverlap) stops[cursor++] else null
        val installStop = stops[cursor++]
        val cancelStop = stops[cursor]
        val initialFocus = allowStop ?: cancelStop
        val installEnabled = !busy && !kidsBlocked && allowChecked

        TvDialogPanel(
            scale = scale,
            title = "Install this add-on?",
            stops = stops,
            focus = initialFocus,
            dismiss = { if (!busy) cancel() },
            actions = {
                TvDialogAction(
                    scale = scale,
                    label = if (form.pending) "Installing\u2026" else "Install",
                    stop = installStop,
                    enabled = installEnabled,
                ) {
                    val consent = AddonInstallConsent(
                        allowTracking = true,
                        overlapOptIn = showOverlap && overlapChecked,
                        scopeFingerprint = trackingPreview.scopeFingerprint,
                    )
                    submit(consent)
                }
                TvDialogAction(
                    scale = scale,
                    label = "Cancel",
                    stop = cancelStop,
                    enabled = !busy,
                ) { cancel() }
            },
        ) {
            AddonPreviewCard(trackingPreview.name, host, scale)
            Spacer(Modifier.height((16 * scale).dp))
            Text(
                WATCH_ACTIVITY_HEADING,
                Modifier.semantics { heading() },
                color = Palette.text,
                fontSize = (26 * scale).sp,
                lineHeight = (32 * scale).sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height((12 * scale).dp))
            if (kidsBlocked) {
                Text(
                    WATCH_ACTIVITY_KIDS_NOTE,
                    color = Palette.secondary,
                    fontSize = (22 * scale).sp,
                    lineHeight = (32 * scale).sp,
                )
            } else {
                TvTrackingCheckboxRow(
                    label = WATCH_ACTIVITY_CHECKBOX_LABEL,
                    supporting = watchActivityInstallExplanation(trackingPreview.name),
                    checked = allowChecked,
                    scale = scale,
                    stop = allowStop,
                    enabled = !busy,
                    toggle = { allowChecked = !allowChecked },
                )
                if (showOverlap) {
                    Spacer(Modifier.height((14 * scale).dp))
                    TvOverlapWarningCopy(trackingPreview.providerLabel, scale)
                    Spacer(Modifier.height((12 * scale).dp))
                    TvTrackingCheckboxRow(
                        label = WATCH_ACTIVITY_OVERLAP_OPT_IN,
                        supporting = null,
                        checked = overlapChecked,
                        scale = scale,
                        stop = overlapStop,
                        enabled = !busy,
                        toggle = { overlapChecked = !overlapChecked },
                    )
                }
                if (!allowChecked) {
                    Spacer(Modifier.height((12 * scale).dp))
                    Text(
                        WATCH_ACTIVITY_INSTALL_HINT,
                        color = Palette.secondary,
                        fontSize = (22 * scale).sp,
                        lineHeight = (30 * scale).sp,
                    )
                }
            }
            TvFailure(form.failure, scale)
        }
        return
    }

    val initial = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val displayName = preview?.name?.takeIf { it.isNotBlank() } ?: host
    val previewReady = !previewing && previewError == null
    val canConfirm = !busy && previewReady

    InputPopup(onDismissRequest = { if (!busy) cancel() }) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .78f)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.width(900.dp * scale).clip(RoundedCornerShape(24.dp * scale)).background(Palette.raised)
                    .padding(48.dp * scale),
                verticalArrangement = Arrangement.spacedBy(16.dp * scale),
            ) {
                Text(
                    "Install this add-on?",
                    fontSize = (44 * scale).sp,
                    lineHeight = (50 * scale).sp,
                    letterSpacing = (-0.88f * scale).sp,
                    fontWeight = FontWeight.Bold,
                )
                AddonPreviewCard(displayName, host, scale)
                Text(
                    if (local) "Installs on this TV only. Only install add-ons you trust."
                    else "Installs on every device on ${profileName?.let { "$it\u2019s" } ?: "this"} account. Only install add-ons you trust.",
                    fontSize = (22 * scale).sp,
                    lineHeight = (32 * scale).sp,
                    color = Palette.tertiary,
                )
                if (previewing) Text("Checking add-on\u2026", fontSize = (24 * scale).sp, color = Palette.secondary)
                (previewError ?: form.failure)?.let {
                    Text(
                        it,
                        Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        fontSize = (22 * scale).sp,
                        lineHeight = (30 * scale).sp,
                        color = Palette.danger,
                    )
                }
                Row(Modifier.padding(top = 18.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                    TvAction(
                        Modifier.widthIn(min = 260.dp * scale).heightIn(min = 72.dp * scale),
                        scale,
                        primary = true,
                        requester = initial,
                        enabled = canConfirm,
                        keepFocus = true,
                        activate = { submit(null) },
                    ) { tint -> TvInstallLabel(form.pending, scale, tint) }
                    TvAction(
                        Modifier.widthIn(min = 220.dp * scale).heightIn(min = 72.dp * scale),
                        scale,
                        requester = cancelFocus,
                        enabled = !busy,
                        keepFocus = true,
                        activate = cancel,
                    ) { tint ->
                        Text("Cancel", color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        LaunchedEffect(previewReady) {
            runCatching { if (previewReady) initial.requestFocus() else cancelFocus.requestFocus() }
        }
    }
}

@Composable
internal fun TvInstallLabel(installing: Boolean, scale: Float, tint: Color) {
    if (installing) MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = tint)
    else Icon(Lucide.Plus, null, Modifier.size(28.dp * scale), tint)
    Spacer(Modifier.width(12.dp * scale))
    Text(if (installing) "Installing\u2026" else "Install", color = tint, fontSize = (26 * scale).sp,
        lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun AddonPreviewCard(name: String, host: String, scale: Float) {
    Row(
        Modifier.fillMaxWidth().background(Color.White.copy(alpha = .06f), RoundedCornerShape(16.dp * scale))
            .padding(22.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp * scale),
    ) {
        Box(
            Modifier.size(88.dp * scale).background(Color.White.copy(alpha = .12f), RoundedCornerShape(18.dp * scale)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "A",
                fontSize = tileGlyphSize(40f / 88f, 88.dp * scale),
                fontWeight = FontWeight.Bold,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
            Text(
                name,
                Modifier.readsInFull(true),
                fontSize = (30 * scale).sp,
                lineHeight = (36 * scale).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("From $host", fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, color = Palette.secondary)
        }
    }
}

@Composable
private fun TvTrackingCheckboxRow(
    label: String,
    supporting: String?,
    checked: Boolean,
    scale: Float,
    stop: TvDialogStop?,
    enabled: Boolean,
    toggle: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape((14 * scale).dp)
    val ink = if (focused) Palette.background else Palette.text
    val subInk = if (focused) Color(0xFF4A4945) else Palette.secondary
    Row(
        Modifier
            .tvDialogStop(stop)
            .fillMaxWidth()
            .heightIn(min = (72 * scale).dp)
            .onFocusLook { focused = it }
            .background(if (focused) Palette.text else Color.White.copy(alpha = .06f), shape)
            .pointerToggleable(checked, enabled = enabled, role = Role.Checkbox, shape = shape, onValueChange = { toggle() })
            .semantics {
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
            }
            .padding(horizontal = (24 * scale).dp, vertical = (16 * scale).dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy((18 * scale).dp),
    ) {
        Box(
            Modifier
                .padding(top = (2 * scale).dp)
                .size((30 * scale).dp)
                .clip(RoundedCornerShape((8 * scale).dp))
                .background(if (checked) (if (focused) Palette.background else Palette.text) else Color.Transparent)
                .border((2 * scale).dp, ink.copy(alpha = if (checked) 1f else 0.6f), RoundedCornerShape((8 * scale).dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(Lucide.Check, null, Modifier.size((20 * scale).dp), if (focused) Palette.text else Palette.background)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy((4 * scale).dp)) {
            Text(
                label,
                color = ink,
                fontSize = (24 * scale).sp,
                lineHeight = (30 * scale).sp,
                fontWeight = FontWeight.SemiBold,
            )
            supporting?.let {
                Text(
                    it,
                    color = subInk,
                    fontSize = (20 * scale).sp,
                    lineHeight = (26 * scale).sp,
                )
            }
        }
    }
}
