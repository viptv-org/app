package org.viptv.app.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.priority
import org.viptv.app.images.sizedArtwork
import org.viptv.engine.wire.Card

internal const val ART_ATTEMPTS = 3
private const val ART_RETRY_MILLIS = 400L

internal enum class PictureFrame { Wide, Backdrop, Poster, PosterThumbnail }

internal data class CardArt(val url: String, val poster: Boolean = false)

internal val Card.showId: String get() = parent_identity?.id ?: identity.id

internal fun Card.artFor(frame: PictureFrame): List<CardArt> = buildList {
    fun addArt(url: String?, poster: Boolean = false) {
        if (url.isNullOrBlank() || any { it.url == url } || GoneArtwork.contains(url)) return
        add(CardArt(url, poster))
    }
    fun addWide() {
        addArt(landscape)
        addArt(ShowBackgrounds[showId])
    }
    when (frame) {
        PictureFrame.Wide, PictureFrame.Backdrop -> { addWide(); addArt(poster, poster = true) }
        PictureFrame.Poster -> addArt(poster, poster = true)
        PictureFrame.PosterThumbnail -> { addArt(poster, poster = true); addWide() }
    }
}

@Stable
internal class PictureChoice(private val options: () -> List<CardArt>) {
    private var tried: Set<String> = emptySet()
    private var failures = 0
    private var reportedAttempt = -1
    private var reportedUrl: String? = null
    private var failing by mutableStateOf(false)
    internal var retry by mutableIntStateOf(0)
        private set
    var attempt by mutableIntStateOf(0)
        private set
    var art by mutableStateOf(next())
        private set

    // True only once nothing is left to fall back to, so the plate never flashes between a failed picture and the next one.
    val missing: Boolean get() = art == null || failing

    fun ready() { failing = false }

    fun fail(url: String, throwable: Throwable?) {
        if (url != art?.url || (attempt == reportedAttempt && url == reportedUrl)) return
        reportedAttempt = attempt
        reportedUrl = url
        if (throwable?.isGoneArtwork() == true) GoneArtwork.record(url)
        val settled = throwable?.isFinalArtFailure() == true
        if (!settled) failures++
        tried += url
        val next = next()
        when {
            next != null && (settled || failures >= ART_ATTEMPTS) -> { retry = 0; art = next }
            settled -> { retry = 0; art = null }
            else -> {
                failing = next == null
                if (failures <= ART_ATTEMPTS) retry = failures
            }
        }
    }

    fun again() { attempt++ }

    private fun next(): CardArt? = options().firstOrNull { it.url !in tried }
}

@Composable
internal fun rememberPictureChoice(card: Card?, frame: PictureFrame = PictureFrame.Wide): PictureChoice {
    val choice = remember(card?.landscape, card?.poster, card?.showId, frame) { PictureChoice { card?.artFor(frame).orEmpty() } }
    val failures = choice.retry
    if (failures > 0) LaunchedEffect(choice, failures) {
        delay(ART_RETRY_MILLIS * failures)
        choice.again()
    }
    return choice
}

@Composable
internal fun CardPicture(
    card: Card,
    contentDescription: String?,
    modifier: Modifier = Modifier.fillMaxSize(),
    frame: PictureFrame = PictureFrame.Wide,
    alpha: Float = 1f,
    slotWidth: Int = 0,
    slotHeight: Int = 0,
    choice: PictureChoice = rememberPictureChoice(card, frame),
    plate: @Composable BoxScope.() -> Unit = {},
) {
    Box(modifier) {
        choice.art?.let { art ->
            key(choice.attempt) {
                val framed = art.poster && frame == PictureFrame.Wide
                if (!framed && slotWidth > 0 && slotHeight > 0 && LocalCardOverflow.current) {
                    TouchCardImage(art.url, slotWidth, slotHeight, contentDescription, alpha, choice)
                } else {
                    val model = remember(art.url, framed, slotWidth, slotHeight) {
                        if (slotWidth <= 0 || slotHeight <= 0) art.url
                        else sizedArtwork(art.url, if (framed) slotHeight * 2 / 3 else slotWidth, slotHeight) ?: art.url
                    }
                    if (framed) PosterInLandscape(model, contentDescription, choice::ready) { choice.fail(art.url, it) }
                    else AsyncImage(cardModel(model), contentDescription, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = alpha,
                        onSuccess = { choice.ready() }, onError = { choice.fail(art.url, it.result.throwable) })
                }
            }
        }
        if (choice.missing) plate()
    }
}

// Share the limit across shelves. A single row can otherwise enqueue
// several hardware bitmap uploads alongside the first hero frame.
internal val cardDecoders by lazy { Dispatchers.Default.limitedParallelism(2) }

// TV cards use the measured constraints for sizing. Keep their original
// URLs and cache keys while bounding concurrent uploads on a new grid row.
@Composable
private fun cardModel(url: String): Any {
    if (!LocalTvFocusAnchoring.current) return url
    val context = LocalPlatformContext.current
    return remember(context, url) {
        ImageRequest.Builder(context).data(url).decoderCoroutineContext(cardDecoders).build()
    }
}

// On a reverse swipe, reuse the exact decoded tile from Coil's existing
// bounded cache. A hit needs neither URL rewriting nor an image coroutine.
@Composable
private fun TouchCardImage(url: String, width: Int, height: Int, description: String?, alpha: Float, choice: PictureChoice) {
    val context = LocalPlatformContext.current
    val loader = SingletonImageLoader.get(context)
    val key = remember(url, width, height) { MemoryCache.Key("viptv-card:${width}x$height:$url") }
    val cached = remember(context, loader, key) { loader.memoryCache?.get(key)?.image?.asPainter(context) }
    if (cached != null) {
        if (choice.missing) SideEffect { choice.ready() }
        Image(cached, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = alpha)
    } else {
        val request = remember(context, key) {
            ImageRequest.Builder(context).data(sizedArtwork(url, width, height) ?: url)
                .size(width, height).memoryCacheKey(key)
                .decoderCoroutineContext(cardDecoders).build()
        }
        AsyncImage(request, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = alpha,
            onSuccess = { choice.ready() }, onError = { choice.fail(url, it.result.throwable) })
    }
}

@Composable
private fun PosterInLandscape(poster: String, contentDescription: String?, ready: () -> Unit, fail: (Throwable) -> Unit) {
    Box(Modifier.fillMaxSize().clipToBounds()) {
        val context = LocalPlatformContext.current
        val softFill = remember(context, poster) {
            ImageRequest.Builder(context).data(poster).size(SoftFillWidth, SoftFillWidth * 3 / 2)
                .priority(ImagePriority.Prefetch).build()
        }
        AsyncImage(softFill, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(SoftFillScrim))
        AsyncImage(cardModel(poster), contentDescription, Modifier.fillMaxHeight().aspectRatio(2f / 3).align(Alignment.Center),
            contentScale = ContentScale.Crop, onSuccess = { ready() }, onError = { fail(it.result.throwable) })
    }
}

private const val SoftFillWidth = 16

private val SoftFillScrim = Color.Black.copy(alpha = .45f)
