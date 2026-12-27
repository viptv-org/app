package org.viptv.app.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import org.viptv.app.features.settings.TvConfirmDialog
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.continueTarget
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

// A page whose cards can leave its list offers this; the page owns the confirmation and the request.
internal class ListRemoval(val label: String, val replacesSave: Boolean = false, val continueWatching: Boolean = false, val request: (Card) -> Unit) {
    fun target(card: Card): MutationTarget = if (continueWatching) continueTarget(card) else saveTarget(card)
}

internal val LocalListRemoval = compositionLocalOf<ListRemoval?> { null }

internal const val KEEP_HISTORY_COPY = "Watched history is preserved."

@Composable
internal fun ListRemovalConfirmation(card: Card, label: String, confirm: () -> Unit, dismiss: () -> Unit,
    television: Boolean = false, scale: Float = 1f) {
    if (television) {
        TvConfirmDialog(scale, "$label?", "“${card.title}” leaves this list. $KEEP_HISTORY_COPY", confirm = "Remove",
            danger = true, onConfirm = confirm, onDismiss = dismiss)
        return
    }
    InputAlertDialog(onDismissRequest = dismiss, title = { Text("$label?") },
        text = { Text("“${card.title}” leaves this list. $KEEP_HISTORY_COPY") },
        confirmButton = { DangerConfirmButton("Remove", onClick = confirm) },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
