package org.viptv.app.features.live

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import org.viptv.app.components.frameDelay
import org.viptv.engine.wire.LiveGuide

@Composable
internal fun LiveSurfOverlay(surf: LiveSurf?, guides: Map<String, LiveGuide>, guidesWanted: (List<String>) -> Unit,
    modifier: Modifier = Modifier, nowMillis: Long? = null, showBanner: Boolean = true, content: @Composable () -> Unit) {
    val view = surf?.view ?: LiveSurfView()
    var clock by remember { mutableStateOf(nowMillis ?: liveClock().nowMillis) }
    LaunchedEffect(nowMillis, view.banner, view.entry != null) {
        if (nowMillis != null) { clock = nowMillis; return@LaunchedEffect }
        while (view.banner || view.entry != null) { clock = liveClock().nowMillis; frameDelay(15_000) }
    }
    val shown = view.shown
    LaunchedEffect(shown?.id, view.entry?.match?.id) {
        (shown?.let { surf?.around(it.id) }.orEmpty() + listOfNotNull(view.entry?.match?.id)).takeIf { it.isNotEmpty() }?.let(guidesWanted)
    }
    BoxWithConstraints(modifier.fillMaxSize().onPreviewKeyEvent { event -> event.type == KeyEventType.KeyDown && surf?.entryKey(event.key) == true }) {
        val scale = maxWidth / 1920.dp
        content()
        if (showBanner && view.banner && shown != null)
            TvChannelBanner(shown, view.last, guides[shown.id]?.programs.orEmpty(), clock, scale, unplayable = shown.id == view.unplayable)
        view.entry?.let { entry -> TvNumberEntry(entry, entry.match?.let { guides[it.id]?.programs }.orEmpty(), clock, scale) }
    }
}
