package org.viptv.app.features.player

import androidx.compose.runtime.compositionLocalOf
import org.viptv.engine.wire.Card

internal enum class EpisodeMetadataState { Loading, Ready, Failed }

internal class EpisodePickerMemory { var browsed: String? = null }

internal class EpisodePickerState(
    val metadata: EpisodeMetadataState = EpisodeMetadataState.Ready,
    val pending: String? = null,
    val failed: String? = null,
    val awaitingPresentation: Boolean = false,
    val previousTitle: Card? = null,
    val previousEpisodes: List<Card>? = null,
    val choose: ((Card) -> Unit)? = null,
    val cancel: () -> Unit = {},
    val retryMetadata: () -> Unit = {},
)

internal val LocalEpisodePicker = compositionLocalOf { EpisodePickerState() }
