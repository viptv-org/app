package org.viptv.app.features.home

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.logoRequest
import org.viptv.app.images.priority
import kotlinx.coroutines.*
import org.viptv.engine.wire.Card

internal data class HeroCarousel(val card: Card?, val index: Int, val count: Int,
    val progress: HeroProgress, val cards: List<Card> = emptyList(), val artworkSettled: Boolean = false,
    val select: ((Int) -> Unit)? = null,
    val artworkReady: (String?) -> Unit)

private const val SlideMillis = 8000L
private const val PrefetchLeadMillis = 3000L
private const val TvDecodeLeadMillis = 1500L
internal const val HeroArtworkWaitMillis = 6000L

@Stable
internal class HeroProgress {
    var fraction by mutableFloatStateOf(0f)
        private set
    var steps by mutableIntStateOf(100)
    private var elapsed = 0L
    private var owner: Any? = null

    fun bind(slide: Any?) {
        if (slide == owner) return
        owner = slide; elapsed = 0L; fraction = 0f
    }

    suspend fun run(slide: Any?) {
        bind(slide)
        var last = withFrameMillis { it }
        while (true) {
            val resolution = steps.coerceAtLeast(1).toLong()
            val step = (elapsed * resolution / SlideMillis).coerceAtMost(resolution)
            fraction = step.toFloat() / resolution
            if (elapsed >= SlideMillis) return
            val boundary = ((step + 1) * SlideMillis + resolution - 1) / resolution
            delay((boundary - elapsed).coerceAtLeast(1))
            val now = withFrameMillis { it }
            elapsed = (elapsed + (now - last).coerceAtLeast(0)).coerceAtMost(SlideMillis)
            last = now
        }
    }
}

private suspend fun awaitArtworkWait() {
    var elapsed = 0L
    var last = withFrameMillis { it }
    while (elapsed < HeroArtworkWaitMillis) {
        delay(HeroArtworkWaitMillis - elapsed)
        val now = withFrameMillis { it }
        elapsed += (now - last).coerceAtLeast(0)
        last = now
    }
}

/** A slide's eight-second interval starts once its artwork has decoded, failed, or waited [HeroArtworkWaitMillis]. */
@Composable
internal fun rememberHeroCarousel(cards: List<Card>, enabled: Boolean, scopeKey: Any?, parkAfterPass: Boolean = false, covered: Boolean = false,
    kept: MutableState<String?>? = null, deferPrefetch: Boolean = false): HeroCarousel {
    var shown by kept ?: rememberSaveable(scopeKey) { mutableStateOf<String?>(null) }
    var epoch by remember(scopeKey) { mutableIntStateOf(0) }
    if (parkAfterPass) {
        var rested by remember(scopeKey) { mutableStateOf(!enabled) }
        LaunchedEffect(enabled) { if (enabled && rested) { epoch++; shown = null }; rested = !enabled }
    }
    var parked by remember(scopeKey, epoch, covered) { mutableStateOf(false) }
    val running = enabled && !covered
    val active = cards.indexOfFirst { cardLookupKey(it) == shown }.coerceAtLeast(0)
    val card = cards.getOrNull(active)
    val key = card?.let(::cardLookupKey)
    LaunchedEffect(key, epoch) { if (key != null) shown = key }
    val artwork = card?.landscape?.takeIf(String::isNotBlank) ?: card?.poster?.takeIf(String::isNotBlank)
    var ready by remember(scopeKey, artwork) { mutableStateOf(artwork == null) }
    LaunchedEffect(scopeKey, artwork, ready) { if (!ready) { awaitArtworkWait(); ready = true } }
    val progress = remember(scopeKey, covered) { HeroProgress() }
    val context = LocalPlatformContext.current
    LaunchedEffect(progress, key) { progress.bind(key) }
    LaunchedEffect(key, running, ready, cards.size, epoch) {
        if (running && ready && cards.size > 1 && !parked) {
            progress.run(key)
            if (parkAfterPass && active == cards.lastIndex) parked = true
            else shown = cardLookupKey(cards[(active + 1) % cards.size])
        }
    }
    LaunchedEffect(key, running, ready, cards.size, deferPrefetch) {
        if (running && ready && cards.size > 1) {
            if (parkAfterPass && active == cards.lastIndex) return@LaunchedEffect
            if (parkAfterPass || deferPrefetch) delay(SlideMillis - PrefetchLeadMillis)
            val next = cards[(active + 1) % cards.size]
            withTimeoutOrNull(6000) { coroutineScope {
                val loader = SingletonImageLoader.get(context)
                next.logo?.let { launch { loader.execute(logoRequest(context, it, ImagePriority.Prefetch)) } }
                val backdrop = next.landscape ?: next.poster ?: return@coroutineScope
                val request = ImageRequest.Builder(context).data(backdrop).size(1920, 1080)
                    .precision(coil3.size.Precision.INEXACT).priority(ImagePriority.Prefetch).build()
                // Keep the network head start on TV. If focus leaves the hero
                // before the next slide, cancel without uploading its texture.
                if (parkAfterPass && loader.diskCache != null) {
                    val decodeWindow = launch { delay(PrefetchLeadMillis - TvDecodeLeadMillis) }
                    @OptIn(ExperimentalCoilApi::class)
                    val diskOnly = request.newBuilder().memoryCachePolicy(CachePolicy.READ_ONLY)
                        .decoderFactory(BlackholeDecoder.Factory()).build()
                    loader.execute(diskOnly)
                    decodeWindow.join()
                }
                loader.execute(request)
            } }
        }
    }
    return HeroCarousel(card, active, cards.size, progress, cards, artworkSettled = ready && !covered && (enabled || !parkAfterPass),
        select = { index -> cards.getOrNull(index)?.let { shown = cardLookupKey(it) } }) {
        if (it == artwork) ready = true
    }
}
