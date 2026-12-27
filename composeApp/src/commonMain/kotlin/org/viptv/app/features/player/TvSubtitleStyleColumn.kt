package org.viptv.app.features.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.preferenceTarget
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.subtitleStyleSettings
import org.viptv.app.theme.Palette

@Composable
internal fun TvSubtitleStyleColumn(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit, presses: TrackPanelPresses, opened: SubtitleStyleSetting?,
    open: (SubtitleStyleSetting) -> Unit, modifier: Modifier, scale: Float) {
    var draft by remember(preferences) { mutableStateOf(preferences) }
    var returnTo by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    val focus = remember { FocusRequester() }
    val settings = rememberPageListState()
    val writes = LocalPendingMutation.current
    val target = preferenceTarget(PLAYER_SETTINGS_TARGET)
    val pending = writes.isPending(target)
    val reason = writes.failure(target)
    val unsaved = presses.style.takeIf { reason != null }
    val pressedRow = remember { FocusRequester() }
    val pressed = Modifier.bringIntoViewRequester(rememberFailureReveal(target)).focusRequester(pressedRow)
    val shown = subtitleStyleSettings(draft)
    val pressedHere = if (opened == null) unsaved?.first in shown else unsaved?.first == opened
    val remote = LocalFocusManager.current
    fun LazyListScope.retry() {
        if (writes.canRetry(target)) item(key = "style-error") {
            TvTrackRow("Retry", false, scale, null, compact = true) {
                pressedRow.requestFocus()
                writes.retry(target)
            }
        }
    }
    val elsewhere = @Composable {
        if (reason != null && !pressedHere) ElsewhereNotSaved(unsaved?.first?.row, reason, scale,
            retry = if (writes.canRetry(target)) ({ remote.moveFocus(FocusDirection.Down); writes.retry(target) }) else null)
    }
    if (opened == null) TvTrackColumn("Subtitle style", modifier, scale, settings, elsewhere) {
        shown.forEach { setting ->
            val failed = setting == unsaved?.first
            item(key = setting.name) {
                TvTrackRow(setting.row, false, scale, focus.takeIf { setting == returnTo }, secondary = setting.label(draft), compact = true,
                    error = reason.takeIf { failed }, modifier = if (failed) pressed else Modifier) { open(setting) }
            }
            if (failed) retry()
        }
    } else TvTrackColumn(opened.row, modifier, scale, key(opened) { rememberPageListState() }, elsewhere) {
        val selected = opened.selected(draft)
        opened.choices.forEach { choice ->
            val failed = unsaved == opened to choice
            item(key = choice) {
                TvTrackRow(choice, choice == selected, scale, focus.takeIf { choice == (selected ?: opened.choices.first()) },
                    pending = pending && choice == selected, compact = true, error = reason.takeIf { failed }, modifier = if (failed) pressed else Modifier) {
                    if (!pending) {
                        presses.style = opened to choice
                        draft = opened.choose(draft, choice)
                        update(draft)
                    }
                }
            }
            if (failed) retry()
        }
    }
    LaunchedEffect(opened) {
        if (opened != null) returnTo = opened
        if (returnTo != null) focus.focusWhenPlaced()
    }
}

@Composable
private fun ElsewhereNotSaved(setting: String?, reason: String, scale: Float, retry: (() -> Unit)?) {
    if (retry != null) TvTrackRow("Retry", false, scale, null, secondary = setting, compact = true, error = reason, choose = retry)
    else Column(Modifier.padding(start = 64.dp * scale, end = 16.dp * scale).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        if (setting != null) Text(setting, color = Palette.secondary, fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp)
        Text(reason, color = Palette.danger, fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp)
    }
}
