package org.viptv.app.features.home

import androidx.compose.runtime.*
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.logoRequest
import org.viptv.app.images.priority
import kotlinx.coroutines.*
import org.viptv.engine.wire.Card

internal data class HeroCarousel(val card: Card?, val index: Int, val count: Int,
    val progress: HeroProgress, val artworkReady: (String?) -> Unit)

private const val SlideMillis = 8000L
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
internal fun rememberHeroCarousel(cards: List<Card>, enabled: Boolean, scopeKey: Any?, parkAfterPass: Boolean = false): HeroCarousel {
    var epoch by remember(scopeKey) { mutableIntStateOf(0) }
    if (parkAfterPass) {
        LaunchedEffect(enabled) { if (enabled) epoch++ }
    }
    var index by remember(scopeKey, epoch) { mutableIntStateOf(0) }
    var anchor by remember(scopeKey, epoch) { mutableStateOf<Any?>(null) }
    var parked by remember(scopeKey, epoch) { mutableStateOf(false) }
    val anchored = anchor?.let { shown -> cards.indexOfFirst { org.viptv.app.connection.cardLookupKey(it) == shown }.takeIf { it >= 0 } }
    val active = if (cards.isEmpty()) 0 else anchored ?: (index % cards.size)
    val card = cards.getOrNull(active)
    val key = card?.let { org.viptv.app.connection.cardLookupKey(it) }
    LaunchedEffect(key) { if (key != null) { anchor = key; index = active } }
    val artwork = card?.landscape ?: card?.poster
    var ready by remember(scopeKey, artwork) { mutableStateOf(artwork == null) }
    LaunchedEffect(scopeKey, artwork, ready) { if (!ready) { awaitArtworkWait(); ready = true } }
    val progress = remember(scopeKey) { HeroProgress() }
    val context = LocalPlatformContext.current
    LaunchedEffect(progress, key) { progress.bind(key) }
    LaunchedEffect(key, enabled, ready, cards.size, epoch) {
        if (enabled && ready && cards.size > 1 && !parked) {
            progress.run(key)
            if (active + 1 < cards.size) {
                val next = active + 1
                anchor = org.viptv.app.connection.cardLookupKey(cards[next]); index = next
            } else if (parkAfterPass) {
                parked = true
            } else {
                val next = (active + 1) % cards.size
                anchor = org.viptv.app.connection.cardLookupKey(cards[next]); index = next
            }
        }
    }
    LaunchedEffect(key, enabled, ready, cards.size) {
        if (enabled && ready && cards.size > 1) {
            val next = cards[(active + 1) % cards.size]
            withTimeoutOrNull(6000) { coroutineScope {
                listOfNotNull(
                    (next.landscape ?: next.poster)?.let { ImageRequest.Builder(context).data(it).size(1920, 1080).priority(ImagePriority.Prefetch).build() },
                    next.logo?.let { logoRequest(context, it, ImagePriority.Prefetch) },
                ).map { request -> async { SingletonImageLoader.get(context).execute(request) } }.awaitAll()
            } }
        }
    }
    return HeroCarousel(card, active, cards.size, progress, { if (it == artwork) ready = true })
}
