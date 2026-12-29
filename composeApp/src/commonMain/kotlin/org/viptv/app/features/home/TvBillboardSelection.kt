package org.viptv.app.features.home

import androidx.compose.runtime.State
import androidx.compose.runtime.*
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.*
import org.viptv.engine.wire.Card
import org.viptv.app.components.GoneArtwork
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.artFor

internal data class TvBillboardSelection(val card: Card, val portrait: Boolean)

private const val SelectionSettleMillis = 220L
private const val QuietPollMillis = 16L

@Composable
internal fun rememberTvBillboardSelection(
    focused: State<Card?>,
    browsing: () -> Boolean,
    portrait: () -> Boolean,
    quietForMillis: () -> Long?,
    softArtwork: (Card) -> String? = { null },
    motionBusy: () -> Boolean = { false },
    resolve: (Card) -> Card = { it },
    enrich: (Card) -> Unit = {},
    settleMillis: () -> Long = { SelectionSettleMillis },
    startSettled: Boolean = false,
): TvBillboardSelection? {
    val context = LocalPlatformContext.current
    val raw = focused.value
    val card = raw?.let(resolve)
    LaunchedEffect(raw?.identity) {
        if (raw != null && (raw.logo.isNullOrBlank() || raw.description.isNullOrBlank())) {
            while (quietForMillis()?.let { it < settleMillis() } == true) delay(QuietPollMillis)
            enrich(raw)
        }
    }
    val browsingNow = browsing()
    val portraitNow = portrait()
    var selected by remember { mutableStateOf(card?.takeIf { startSettled && browsingNow }?.let { TvBillboardSelection(it, portraitNow) }) }
    LaunchedEffect(card, browsingNow, portraitNow) {
        if (!browsingNow) return@LaunchedEffect
        val card = card ?: return@LaunchedEffect
        // A held D-pad passes over many cards before the billboard can change.
        if (settleMillis() > SelectionSettleMillis) delay(120)
        withTimeoutOrNull(1200) {
            coroutineScope {
                listOfNotNull(
                    card.artFor(if (portraitNow) PictureFrame.Poster else PictureFrame.Backdrop).firstOrNull()?.url?.let {
                        ImageRequest.Builder(context).data(it).size(if (portraitNow) 280 else 1160, if (portraitNow) 420 else 620).scale(coil3.size.Scale.FILL).build()
                    },
                    card.logo?.takeUnless(GoneArtwork::contains)?.let { org.viptv.app.images.logoRequest(context, it) },
                    if (portraitNow) softArtwork(card)?.let { ImageRequest.Builder(context).data(it).size(480, 155).build() } else null,
                ).map { request -> async { SingletonImageLoader.get(context).execute(request) } }.awaitAll()
            }
        }
        while (true) {
            val quiet = quietForMillis()
            if ((quiet == null || quiet >= settleMillis()) && !motionBusy()) break
            delay(QuietPollMillis)
        }
        selected = TvBillboardSelection(card, portraitNow)
    }
    return selected
}
