package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.Button
import org.viptv.app.components.MutationSpinner
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.theme.Palette

@Composable
internal fun AddonInstallForm(
    address: TextFieldState,
    busy: Boolean,
    install: () -> Unit,
    compact: Boolean = false,
    dismiss: (() -> Unit)? = null,
    preview: AddonInstallPreview? = null,
    allowTracking: Boolean = false,
    onAllowTrackingChange: (Boolean) -> Unit = {},
    overlapOptIn: Boolean = false,
    onOverlapOptInChange: (Boolean) -> Unit = {},
    previewing: Boolean = false,
    previewError: String? = null,
) {
    val activeBusy = busy || previewing
    val trackingPreview = preview?.takeIf { it.tracking }
    val trackingBlocked = trackingPreview != null && (trackingPreview.kids || !trackingPreview.canInstall || !allowTracking)
    val canInstall = !activeBusy && address.text.isNotBlank() && !trackingBlocked
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (compact) "Add-on URL" else "Add from a link", fontSize = 14.sp)
        val field: @Composable (Modifier) -> Unit = { modifier ->
            AddonUrlField(address, !activeBusy, modifier, dismiss)
        }
        val action: @Composable (Modifier) -> Unit = { modifier ->
            Button(
                onClick = install,
                enabled = canInstall,
                modifier = modifier.heightIn(min = 50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background),
            ) {
                if (activeBusy) {
                    MutationSpinner(16.dp, color = Palette.background)
                    Spacer(Modifier.width(8.dp))
                    Text("Installing\u2026")
                } else {
                    Text("Install")
                }
            }
        }
        if (trackingPreview != null) {
            field(Modifier.fillMaxWidth())
            AddonTrackingInstallBlock(
                preview = trackingPreview,
                allowChecked = allowTracking,
                onAllowChange = onAllowTrackingChange,
                overlapChecked = overlapOptIn,
                onOverlapChange = onOverlapOptInChange,
                enabled = !activeBusy,
            )
            action(if (compact) Modifier.fillMaxWidth() else Modifier)
        } else if (compact) {
            field(Modifier.fillMaxWidth())
            action(Modifier.fillMaxWidth())
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                field(Modifier.weight(1f))
                action(Modifier)
            }
        }
        previewError?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = Palette.danger, fontSize = 13.sp)
        }
        Text("Only install add-ons you trust. You can remove one at any time.", color = Palette.secondary, fontSize = 13.sp)
    }
}
