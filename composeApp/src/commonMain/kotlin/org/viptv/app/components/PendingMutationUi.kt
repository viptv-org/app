package org.viptv.app.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.CircleAlert
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.RotateCcw
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.PendingMutations
import org.viptv.app.theme.Palette

/** The pending state of every mutating control, read by the element it acts on. */
internal class PendingMutationUi(val pending: PendingMutations = PendingMutations(), val retry: (MutationTarget) -> Unit = {}) {
    fun isPending(target: MutationTarget) = pending.isPending(target)
    fun failure(target: MutationTarget) = pending.failure(target)
    fun canRetry(target: MutationTarget) = pending.canRetry(target)
}

internal val LocalPendingMutation = compositionLocalOf { PendingMutationUi() }

/** The save of one open form: running since the press, and a failure only after this form was [sent]. */
internal class FormSave(val pending: Boolean, val failure: String?, val sent: () -> Unit)

@Composable
internal fun rememberFormSave(target: MutationTarget): FormSave {
    val mutations = LocalPendingMutation.current
    var sent by remember(target) { mutableStateOf(false) }
    return FormSave(mutations.isPending(target), mutations.failure(target).takeIf { sent }) { sent = true }
}

@Composable
internal fun FormFailure(reason: String?, modifier: Modifier = Modifier, fontSize: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified) {
    if (reason == null) return
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(reason) { withFrameNanos { }; view.bringIntoView() }
    Text(reason, modifier.bringIntoViewRequester(view), color = Palette.danger, fontSize = fontSize, lineHeight = lineHeight)
}

@Composable
internal fun FormSaveLabel(pending: Boolean, label: String, running: String = "Saving…", color: Color = Color.Unspecified) {
    if (pending) {
        MutationSpinner(16.dp, color = LocalContentColor.current)
        Spacer(Modifier.width(8.dp))
        Text(running)
    } else Text(label, color = color)
}

internal fun saveActionLabel(saved: Boolean) = if (saved) "Remove from My List" else "Add to My List"

// The name belongs to the control: the pending state swaps its icon for an unnamed spinner.
internal fun Modifier.saveActionName(saved: Boolean) = semantics { contentDescription = saveActionLabel(saved) }

@Composable
internal fun MutationSpinner(size: Dp, color: Color = Palette.text, strokeWidth: Dp = 2.dp, scale: Float = 1f) {
    CircularProgressIndicator(Modifier.size(size * scale), color = color, strokeWidth = strokeWidth * scale)
}

/** The inline error and Retry a failed write leaves beside the control it acted on. */
@Composable
private fun InlineMutationError(message: String, retry: (() -> Unit)?, modifier: Modifier = Modifier, scale: Float = 1f) {
    val icon: @Composable () -> Unit = { Icon(Lucide.CircleAlert, null, Modifier.size(16.dp * scale), tint = Palette.danger) }
    val line: @Composable (Modifier) -> Unit = { text ->
        Text(message, text.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.danger,
            fontSize = (13 * scale).sp, lineHeight = (18 * scale).sp)
    }
    val again: @Composable () -> Unit = {
        if (retry != null) TextButton(onClick = retry, contentPadding = PaddingValues(horizontal = 8.dp * scale),
            interactionSource = rememberFocusLookInteractions()) {
            Text("Retry", color = Palette.text, fontSize = (13 * scale).sp, fontWeight = FontWeight.SemiBold)
        }
    }
    // Narrower than a menu row the message and Retry stop sharing a line, so the Retry drops under the message.
    BoxWithConstraints(modifier) {
        if (maxWidth < 220.dp * scale) Column(verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                icon(); line(Modifier.weight(1f))
            }
            again()
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp * scale)) {
            icon(); line(Modifier.weight(1f, fill = false)); again()
        }
    }
}

/**
 * The failure line a surface draws beside the control it acted on, and nothing while its write is well.
 * Retry is only offered where the same write can still go through. A TV card leaves [retry] to its title menu:
 * a button nested in a grid cell never takes the D-pad. On TV [control] takes the remote back before Retry goes.
 */
@Composable
internal fun MutationFailure(target: MutationTarget, modifier: Modifier = Modifier, scale: Float = 1f, retry: Boolean = true,
    control: FocusRequester? = null) {
    val mutations = LocalPendingMutation.current
    mutations.failure(target)?.let { message ->
        InlineMutationError(message, retry = if (retry && mutations.canRetry(target)) ({ control?.requestFocus(); mutations.retry(target) }) else null,
            modifier = modifier, scale = scale)
    }
}

/**
 * Scrolls a control and why its write failed into view when the answer comes: the press can be on the last row of the screen.
 * A title stands in several rows at once, so only the card that was [pressed] scrolls.
 */
@Composable
internal fun Modifier.revealedOnFailure(target: MutationTarget, pressed: Boolean = true): Modifier =
    bringIntoViewRequester(rememberFailureReveal(target.takeIf { pressed }))

/** The same for a row of a list, held by the list: the row itself can be gone while its answer is out. */
@Composable
internal fun rememberFailureReveal(target: MutationTarget?): BringIntoViewRequester {
    val mutations = LocalPendingMutation.current
    val failure = target?.let(mutations::failure)
    val view = remember { BringIntoViewRequester() }
    var seen by remember(target) { mutableStateOf(failure) }
    LaunchedEffect(target, failure) {
        val arrived = failure != null && failure != seen
        seen = failure
        if (arrived) { withFrameNanos { }; view.bringIntoView() }
    }
    return view
}

/** Runs a failed TV write again, and is not there when that cannot help. */
@Composable
internal fun TvRetryAction(target: MutationTarget, scale: Float, modifier: Modifier = Modifier, ring: Boolean = false,
    left: FocusRequester? = null, onRetry: (() -> Unit)? = null) {
    val mutations = LocalPendingMutation.current
    if (!mutations.canRetry(target)) return
    TvAction(modifier, scale, ring = ring, left = left, activate = { if (onRetry != null) onRetry() else mutations.retry(target) },
        contentPadding = PaddingValues(horizontal = TvRetryPadding * scale), arrangement = Arrangement.Start) { tint -> TvRetryLabel(tint, scale) }
}

internal val TvRetryPadding = 24.dp

/** What a TV control shows while a press on it runs its failed write again. */
@Composable
internal fun TvRetryLabel(tint: Color, scale: Float) {
    Icon(Lucide.RotateCcw, null, Modifier.size(28.dp * scale), tint)
    Spacer(Modifier.width(10.dp * scale))
    Text("Retry", color = tint, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
}
