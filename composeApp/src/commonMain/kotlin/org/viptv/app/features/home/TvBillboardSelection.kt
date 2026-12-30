package org.viptv.app.features.home

import androidx.compose.runtime.State
import androidx.compose.runtime.*
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.SuccessResult
import coil3.size.Scale
import kotlin.math.roundToInt
import coil3.request.ImageRequest
import kotlinx.coroutines.*
import org.viptv.engine.wire.Card
import org.viptv.app.components.GoneArtwork
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.artFor

internal data class TvBillboardSelection(
    val card: Card,
    val portrait: Boolean,
    val artwork: LoadedArtwork? = null,
    val soft: LoadedArtwork? = null,
)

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
    pixelScale: Float = 1f,
    preview: Card? = null,
    previewPortrait: Boolean = false,
): TvBillboardSelection? {
    val context = LocalPlatformContext.current
    val raw = focused.value
    val card = (raw ?: preview)?.let(resolve)
    LaunchedEffect(raw?.identity) {
        if (raw != null && (raw.logo.isNullOrBlank() || raw.description.isNullOrBlank())) {
            while (quietForMillis()?.let { it < settleMillis() } == true) delay(QuietPollMillis)
            enrich(raw)
        }
    }
    val browsingNow = browsing()
    val portraitNow = if (browsingNow) portrait() else previewPortrait
    var selected by remember { mutableStateOf(card?.takeIf { startSettled && browsingNow }?.let { TvBillboardSelection(it, portraitNow) }) }
    LaunchedEffect(card, browsingNow, portraitNow, pixelScale) {
        // A first downward press should not have to build the summary. Warm
        // only the entry card, and only after the hero artwork has arrived.
        if (!browsingNow && (preview == null || selected != null)) return@LaunchedEffect
        val card = card ?: return@LaunchedEffect
        val shown = selected
        if (shown?.card == card && shown.portrait == portraitNow && shown.artwork != null) return@LaunchedEffect
        // Leave the entry preview immediate. On later moves, let focus land
        // before starting a poster, background and logo decode. Moving again
        // cancels this effect before the images reach the GPU.
        if (browsingNow && shown != null && shown.card.identity != card.identity) {
            delay(minOf(settleMillis(), SelectionSettleMillis))
            while (motionBusy()) delay(QuietPollMillis)
        }
        val loader = SingletonImageLoader.get(context)
        val prepared = withTimeoutOrNull(1200) {
            // Build the requests outside the focus frame. Hand the successful
            // decodes directly to the dissolve, including the quarter-size blur.
            withContext(Dispatchers.Default) {
                fun pixels(value: Int) = (value * pixelScale).roundToInt().coerceAtLeast(1)
                suspend fun load(url: String?, w: Int, h: Int): LoadedArtwork? {
                    if (url == null) return null
                    val request = ImageRequest.Builder(context).data(url).size(pixels(w), pixels(h)).scale(Scale.FILL).build()
                    val result = loader.execute(request) as? SuccessResult ?: return null
                    return LoadedArtwork(url, result.image.asPainter(context))
                }
                val image = async {
                    val frame = if (portraitNow) PictureFrame.Poster else PictureFrame.Backdrop
                    val url = card.artFor(frame).firstOrNull()?.url
                    if (portraitNow) load(url, 280, 420) else load(url, 1160, 620)
                }
                val soft = async { if (portraitNow) load(softArtwork(card), 480, 155) else null }
                card.logo?.takeUnless(GoneArtwork::contains)?.let {
                    loader.execute(org.viptv.app.images.logoRequest(context, it))
                }
                TvBillboardSelection(card, portraitNow, image.await(), soft.await())
            }
        }
        while (true) {
            val quiet = quietForMillis()
            if ((quiet == null || quiet >= settleMillis()) && !motionBusy()) break
            delay(QuietPollMillis)
        }
        selected = prepared ?: TvBillboardSelection(card, portraitNow)
    }
    return selected
}
