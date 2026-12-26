package org.viptv.app.features.player

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.preferenceTarget
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.subtitleStyleSettings

@Composable
internal fun TvSubtitleStyleColumn(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit, opened: SubtitleStyleSetting?,
    open: (SubtitleStyleSetting) -> Unit, modifier: Modifier, scale: Float) {
    var draft by remember(preferences) { mutableStateOf(preferences) }
    var returnTo by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    val focus = remember { FocusRequester() }
    val settings = rememberPageListState()
    val writes = LocalPendingMutation.current
    val target = preferenceTarget(PLAYER_SETTINGS_TARGET)
    val pending = writes.isPending(target)
    if (opened == null) TvTrackColumn("Subtitle style", modifier, scale, settings) {
        writes.failure(target)?.let { reason -> item(key = "style-error") {
            TvTrackRow("Retry", false, scale, null, enabled = writes.canRetry(target), secondary = reason, compact = true) { writes.retry(target) }
        } }
        items(subtitleStyleSettings(draft), key = { it.name }) { setting ->
            TvTrackRow(setting.row, false, scale, focus.takeIf { setting == returnTo }, secondary = setting.label(draft), compact = true) { open(setting) }
        }
    } else TvTrackColumn(opened.row, modifier, scale, key(opened) { rememberPageListState() }) {
        val selected = opened.selected(draft)
        writes.failure(target)?.let { reason -> item(key = "style-error") {
            TvTrackRow("Retry", false, scale, null, enabled = writes.canRetry(target), secondary = reason, compact = true) { writes.retry(target) }
        } }
        items(opened.choices, key = { it }) { choice ->
            TvTrackRow(choice, choice == selected, scale, focus.takeIf { choice == (selected ?: opened.choices.first()) },
                pending = pending && choice == selected, compact = true) {
                if (!pending) {
                    draft = opened.choose(draft, choice)
                    update(draft)
                }
            }
        }
    }
    LaunchedEffect(opened) {
        if (opened != null) returnTo = opened
        if (returnTo != null) focus.focusWhenPlaced()
    }
}
