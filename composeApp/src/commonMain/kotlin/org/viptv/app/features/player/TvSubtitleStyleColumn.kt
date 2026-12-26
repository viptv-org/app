package org.viptv.app.features.player

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.preferenceTarget
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.subtitleStyleSettings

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
    fun LazyListScope.retry(says: String? = null) {
        if (writes.canRetry(target)) item(key = "style-error") {
            TvTrackRow("Retry", false, scale, null, secondary = says, compact = true) {
                if (unsaved != null) pressedRow.requestFocus()
                writes.retry(target)
            }
        }
    }
    if (opened == null) TvTrackColumn("Subtitle style", modifier, scale, settings) {
        if (unsaved == null) retry(reason)
        subtitleStyleSettings(draft).forEach { setting ->
            val failed = setting == unsaved?.first
            item(key = setting.name) {
                TvTrackRow(setting.row, false, scale, focus.takeIf { setting == returnTo }, secondary = setting.label(draft), compact = true,
                    error = reason.takeIf { failed }, modifier = if (failed) pressed else Modifier) { open(setting) }
            }
            if (failed) retry()
        }
    } else TvTrackColumn(opened.row, modifier, scale, key(opened) { rememberPageListState() }) {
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
