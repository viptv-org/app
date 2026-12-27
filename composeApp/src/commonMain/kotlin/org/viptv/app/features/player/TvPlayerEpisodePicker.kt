package org.viptv.app.features.player

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.viptv.engine.wire.Card

@Composable
internal fun TvPlayerEpisodePicker(episodes: List<Card>, scale: Float, current: Card?, choose: (Card) -> Unit, close: () -> Unit,
    show: String? = null, memory: EpisodePickerMemory = remember { EpisodePickerMemory() }) {
    val state = LocalEpisodePicker.current
    PlayerEpisodeRows(current, episodes, EpisodePickerLayout.Television, scale, show, WindowInsets(0, 0, 0, 0), memory,
        state.metadata, state.pending, state.failed, choose, close, state.retryMetadata)
}
