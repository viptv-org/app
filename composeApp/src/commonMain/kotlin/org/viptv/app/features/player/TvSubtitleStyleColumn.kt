package org.viptv.app.features.player

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.subtitleStyleSettings

/** The five settings, or the values of the [opened] one in their place. */
@Composable
internal fun TvSubtitleStyleColumn(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit, opened: SubtitleStyleSetting?,
    open: (SubtitleStyleSetting) -> Unit, modifier: Modifier, scale: Float, timing: (@Composable () -> Unit)?) {
    var draft by remember(preferences) { mutableStateOf(preferences) }
    var returnTo by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    val focus = remember { FocusRequester() }
    val settings = rememberLazyListState()
    if (opened == null) TvTrackColumn("Subtitle style", modifier, scale, settings) {
        if (timing != null) item(key = "timing") { timing() }
        items(subtitleStyleSettings(draft), key = { it.name }) { setting ->
            TvTrackRow("${setting.row}  ${setting.label(draft)}", false, scale, focus.takeIf { setting == returnTo }) { open(setting) }
        }
    } else TvTrackColumn(opened.row, modifier, scale, key(opened) { rememberLazyListState() }) {
        val selected = opened.selected(draft)
        items(opened.choices, key = { it }) { choice ->
            TvTrackRow(choice, choice == selected, scale, focus.takeIf { choice == (selected ?: opened.choices.first()) }) {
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
