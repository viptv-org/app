package org.viptv.app.features.player

import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.state.AUDIO_LANGUAGE_TARGET
import org.viptv.app.state.preferenceTarget

internal class TrackPanelPresses {
    var audio by mutableStateOf<Int?>(null)
    var style by mutableStateOf<Pair<SubtitleStyleSetting, String>?>(null)
}

internal class UnsavedChoice(val reason: String?, val retry: (() -> Unit)?, val reveal: Modifier)

@Composable
internal fun TrackPanelPresses.unsavedAudio(track: Int): UnsavedChoice {
    val mutations = LocalPendingMutation.current
    val target = preferenceTarget(AUDIO_LANGUAGE_TARGET).takeIf { audio == track }
    val reveal = Modifier.bringIntoViewRequester(rememberFailureReveal(target))
    if (target == null) return UnsavedChoice(null, null, reveal)
    return UnsavedChoice(mutations.failure(target), if (mutations.canRetry(target)) ({ mutations.retry(target) }) else null, reveal)
}
