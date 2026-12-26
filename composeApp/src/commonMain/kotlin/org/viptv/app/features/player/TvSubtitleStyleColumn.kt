package org.viptv.app.features.player

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.subtitleStyleSettings
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.preferenceTarget

@Composable
internal fun TvSubtitleStyleColumn(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit, presses: TrackPanelPresses, opened: SubtitleStyleSetting?,
    open: (SubtitleStyleSetting) -> Unit, modifier: Modifier, scale: Float, timing: (@Composable () -> Unit)?) {
    var draft by remember(preferences) { mutableStateOf(preferences) }
    var returnTo by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    val focus = remember { FocusRequester() }
    val settings = rememberPageListState()
    val target = preferenceTarget(PLAYER_SETTINGS_TARGET)
    val unsaved = LocalPendingMutation.current.failure(target)
    val reveal = Modifier.bringIntoViewRequester(rememberFailureReveal(target))
    if (opened == null) TvTrackColumn("Subtitle style", modifier, scale, settings) {
        if (timing != null) item(key = "timing") { timing() }
        items(subtitleStyleSettings(draft), key = { it.name }) { setting ->
            val pressed = presses.style?.first == setting
            TvTrackRow("${setting.row}  ${setting.label(draft)}", false, scale, focus.takeIf { setting == returnTo },
                error = unsaved.takeIf { pressed }, modifier = if (pressed) reveal else Modifier) { open(setting) }
        }
    } else TvTrackColumn(opened.row, modifier, scale, key(opened) { rememberPageListState() }) {
        val selected = opened.selected(draft)
        items(opened.choices, key = { it }) { choice ->
            val pressed = presses.style == opened to choice
            TvTrackRow(choice, choice == selected, scale, focus.takeIf { choice == (selected ?: opened.choices.first()) },
                error = unsaved.takeIf { pressed }, modifier = if (pressed) reveal else Modifier) {
                presses.style = opened to choice
                draft = opened.choose(draft, choice)
                update(draft)
            }
        }
    }
    LaunchedEffect(opened) {
        if (opened != null) returnTo = opened
        if (returnTo != null) focus.focusWhenPlaced()
    }
}
