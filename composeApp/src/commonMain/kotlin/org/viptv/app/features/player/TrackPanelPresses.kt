package org.viptv.app.features.player

import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.player.PlaybackTrackKind
import org.viptv.app.player.PlayerCommand
import org.viptv.app.state.trackChoiceTarget

internal class TrackPanelPresses {
    private val tracks = mutableStateMapOf<PlaybackTrackKind, Int?>()
    var style by mutableStateOf<Pair<SubtitleStyleSetting, String>?>(null)

    fun pressed(choice: PlayerCommand.SelectTrack) { tracks[choice.kind] = choice.id }
    fun isPressed(kind: PlaybackTrackKind, ids: List<Int?>) = kind in tracks && tracks[kind] in ids
}

internal class UnsavedChoice(val reason: String?, val retry: (() -> Unit)?, val reveal: Modifier)

@Composable
internal fun TrackPanelPresses.unsaved(kind: PlaybackTrackKind, ids: List<Int?>): UnsavedChoice {
    val mutations = LocalPendingMutation.current
    val target = trackChoiceTarget(kind).takeIf { isPressed(kind, ids) }
    val reveal = Modifier.bringIntoViewRequester(rememberFailureReveal(target))
    if (target == null) return UnsavedChoice(null, null, reveal)
    return UnsavedChoice(mutations.failure(target), if (mutations.canRetry(target)) ({ mutations.retry(target) }) else null, reveal)
}
