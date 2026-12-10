package org.viptv.app.preview

import androidx.compose.runtime.Composable
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.TvLiveScreen

@Composable
internal fun PreviewTvGuide(variant: String, watch: (LiveChannel) -> Unit) {
    val channels = when (variant) {
        "Empty" -> emptyList()
        "NoGuide" -> PreviewTvLive.channels.map { it.copy(programs = emptyList()) }
        else -> PreviewTvLive.channels
    }
    TvLiveScreen(channels, PreviewLive.now, watch, PreviewTvLive.categories)
}
