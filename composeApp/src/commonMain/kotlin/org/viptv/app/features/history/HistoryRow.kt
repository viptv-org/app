package org.viptv.app.features.history

import org.viptv.app.components.AppTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Ellipsis
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.CardPicture
import org.viptv.app.components.DropdownMenuItem
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.InputMenu
import org.viptv.app.components.TextButton
import org.viptv.app.features.settings.TvDialogAction
import org.viptv.app.features.settings.TvDialogField
import org.viptv.app.features.settings.TvDialogPanel
import org.viptv.app.features.settings.rememberTvDialogStop
import org.viptv.app.components.pointerClickable
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.state.watchedTarget
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.artworkBesideText
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

@Composable
internal fun HistoryRow(display: HistoryDisplay, phone: Boolean, open: (Card) -> Unit,
    correct: (HistoryCorrection) -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    var resume by remember { mutableStateOf(false) }
    val card = display.entry.card
    val progress = display.progressFraction()
    val target = watchedTarget(card)
    val pending = LocalPendingMutation.current.isPending(target)
    Column(Modifier.revealedOnFailure(target)) {
        Row(modifier.fillMaxWidth().pointerClickable(shape = RectangleShape) { open(card) }.padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(if (phone) 12.dp else 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(if (phone) artworkBesideText(136.dp) else 160.dp).aspectRatio(16f / 9)
                .clip(RoundedCornerShape(8.dp)).background(Palette.raised)) {
                CardPicture(card, card.title)
                if (progress > 0.0) LinearProgressIndicator(progress = { progress.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = Palette.accent, trackColor = Palette.raised)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(card.title, Modifier.allowsTruncation("media title in watch history row"), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = if (phone) 2 else 1, overflow = TextOverflow.Ellipsis)
                display.captionLines().forEach { line ->
                    Text(line, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                display.importedNote()?.let { note ->
                    Text(note, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box {
                AccessibleIconButton(Lucide.Ellipsis, "History actions", { menu = true }, iconSize = 18.dp, wash = null)
                InputMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("View details") }, onClick = { menu = false; open(card) })
                    DropdownMenuItem(text = { Text(if (pending) "Saving…" else if (display.watched) "Mark unwatched" else "Mark watched") },
                        enabled = !pending, onClick = {
                            menu = false
                            correct(if (display.watched) HistoryCorrection.Unwatched else HistoryCorrection.Watched)
                        })
                    DropdownMenuItem(text = { Text("Resume at…") }, enabled = !pending && display.duration > 0.0,
                        onClick = { menu = false; resume = true })
                }
            }
        }
        MutationFailure(target, Modifier.fillMaxWidth().padding(bottom = 4.dp))
    }
    if (resume) ResumePositionDialog(display.position.toLong(), display.duration, onDismiss = { resume = false },
        onSave = { seconds -> resume = false; correct(HistoryCorrection.Position(seconds)) })
}

@Composable
internal fun ResumePositionDialog(initialSeconds: Long, duration: Double, onDismiss: () -> Unit, onSave: (Long) -> Unit,
    television: Boolean = false, scale: Float = 1f) {
    var text by remember { mutableStateOf(initialSeconds.coerceAtLeast(0).toString()) }
    val maxSeconds = duration.toLong().coerceAtLeast(0)
    val value = text.toLongOrNull()
    val valid = value != null && value in 0..(if (maxSeconds > 0) maxSeconds else Long.MAX_VALUE)
    if (television) {
        val field = rememberTvDialogStop()
        val save = rememberTvDialogStop()
        TvDialogPanel(scale, "Resume at (seconds)", stops = listOf(field, save), focus = field, dismiss = onDismiss, actions = {
            TvDialogAction(scale, "Cancel") { onDismiss() }
            TvDialogAction(scale, "Save position", stop = save, enabled = valid) { value?.let(onSave) }
        }) {
            TvDialogField("Resume at (seconds)", text, scale, enabled = true, stop = field, invalid = !valid,
                change = { next -> text = next.filter(Char::isDigit).take(9) })
            if (maxSeconds > 0) Text("Up to $maxSeconds seconds.", Modifier.padding(top = (12 * scale).dp),
                color = Palette.secondary, fontSize = (22 * scale).sp)
        }
        return
    }
    InputAlertDialog(onDismissRequest = onDismiss, title = { Text("Resume at (seconds)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppTextField(text, { next -> text = next.filter(Char::isDigit).take(9) }, Modifier.fillMaxWidth(), label = "Resume at (seconds)",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = !valid, onEscape = onDismiss)
                if (maxSeconds > 0) Text("Up to $maxSeconds seconds.", color = Palette.secondary, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { value?.let(onSave) }, enabled = valid) { Text("Save position") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
