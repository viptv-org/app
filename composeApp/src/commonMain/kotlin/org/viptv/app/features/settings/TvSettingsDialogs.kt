package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun TvLeaveConfirmation(local: Boolean, scale: Float, confirm: () -> Unit, dismiss: () -> Unit) {
    TvConfirmDialog(scale, if (local) changeConnectionTitle else "Sign out of this TV?",
        if (local) changeConnectionBody(television = true) else "Your profiles and progress stay on your account.",
        confirm = if (local) changeConnectionAction else "Sign out", danger = true,
        onConfirm = confirm, onDismiss = dismiss)
}

// current is the label the row shows, so the list opens on the value already in use.
internal data class TvSettingsChoice(val title: String, val values: List<String>, val current: String?, val select: (String) -> Unit)

@Composable
internal fun TvSettingsChoiceDialog(choice: TvSettingsChoice, scale: Float, keepOpen: Boolean = false,
    preview: (@Composable () -> Unit)? = null, pending: Boolean = false, dismiss: () -> Unit) {
    val stops = rememberTvDialogStops(choice.values.size + 1)
    val checked = choice.values.indexOf(choice.current)
    val cancel = stops.last()
    val initial = remember(choice.title) { stops.getOrElse(checked) { stops.first() } }
    TvDialogPanel(scale, choice.title, stops = stops, focus = initial, dismiss = dismiss, actions = {
        TvDialogAction(scale, if (keepOpen) "Done" else "Cancel", stop = cancel) { dismiss() }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy((8 * scale).dp)) {
            preview?.invoke()
            choice.values.forEachIndexed { index, value ->
                TvDialogChoiceRow(value, selected = index == checked, scale = scale, stop = stops[index],
                    detail = if (pending && index == checked) "Saving…" else subtitleModeNote(subtitleModeValue(value))) {
                    if (!pending) { choice.select(value); if (!keepOpen) dismiss() }
                }
            }
        }
    }
}
