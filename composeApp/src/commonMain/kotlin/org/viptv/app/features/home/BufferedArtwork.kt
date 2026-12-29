package org.viptv.app.features.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import coil3.compose.*
import coil3.request.ImageRequest
import org.viptv.app.components.motionSpec
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.priority
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull

internal data class LoadedArtwork(val url: String, val painter: Painter)

@Composable
internal fun BufferedArtwork(url: String?, modifier: Modifier, alignment: Alignment = Alignment.Center, priority: ImagePriority = ImagePriority.Hero, onReady: (String?) -> Unit = {}, onError: (String, Throwable?) -> Unit = { _, _ -> }) {
    if (!org.viptv.app.components.LocalTvFocusAnchoring.current) {
        LegacyBufferedArtwork(url, modifier, alignment, priority, onReady, onError)
        return
    }
    TvBufferedArtwork(url, modifier, alignment, priority, onReady, onError)
}

@Composable
internal fun TvBufferedArtwork(url: String?, modifier: Modifier, alignment: Alignment = Alignment.Center,
    priority: ImagePriority = ImagePriority.Hero, onReady: (String?) -> Unit = {},
    onError: (String, Throwable?) -> Unit = { _, _ -> }, prepared: LoadedArtwork? = null,
    decorate: (@Composable BoxScope.(Painter, Modifier) -> Unit)? = null) {
    val supplied = prepared?.takeIf { it.url == url }
    var first: Painter? = null
    var imageSize: Modifier = Modifier
    val image = if (supplied != null) supplied else {
        val size = rememberConstraintsSizeResolver()
        val context = LocalPlatformContext.current
        val request = remember(context, url, size, priority) { ImageRequest.Builder(context).data(url).size(size).priority(priority).build() }
        val incoming = rememberAsyncImagePainter(request, contentScale = ContentScale.Crop)
        first = incoming
        imageSize = size
        val state by incoming.state.collectAsState()
        val error = state as? AsyncImagePainter.State.Error
        if (error != null && url != null && error.result.request.data == url) {
            LaunchedEffect(url, error) { onError(url, error.result.throwable) }
        }
        val ready = (state as? AsyncImagePainter.State.Success)?.takeIf { it.result.request.data == url }
        if (ready != null && url != null) LoadedArtwork(url, ready.painter) else null
    }
    // Keep the same dissolve state through cache hits, timeouts and fallbacks.
    if (decorate == null) ArtworkDissolve(image, modifier.then(imageSize), alignment, onReady, first = first, decorate = null)
    else ArtworkDissolve(image, modifier, alignment, onReady, first = first) { painter ->
        decorate(painter, imageSize)
    }
}

@Composable
internal fun ArtworkDissolve(ready: LoadedArtwork?, modifier: Modifier, alignment: Alignment = Alignment.Center, onReady: (String?) -> Unit = {}, first: Painter? = null,
    decorate: (@Composable BoxScope.(Painter) -> Unit)? = null) {
    var shown by remember { mutableStateOf<LoadedArtwork?>(null) }
    var outgoing by remember { mutableStateOf<LoadedArtwork?>(null) }
    val fade = remember { Animatable(1f) }
    val dissolve = motionSpec<Float>(tween(180))
    val latest by rememberUpdatedState(ready)
    val readyCallback by rememberUpdatedState(onReady)
    // Finish each short dissolve before taking the newest ready image: cancelling midway promotes a half-transparent image to opaque and flashes.
    LaunchedEffect(Unit) {
        snapshotFlow { latest }.filterNotNull().conflate().collect { ready ->
            if (ready.url != shown?.url) {
                outgoing = shown
                fade.snapTo(if (outgoing == null) 1f else 0f)
                shown = ready
                readyCallback(ready.url)
                if (outgoing != null) fade.animateTo(1f, dissolve)
                outgoing = null
            }
        }
    }
    Box(modifier) {
        if (shown == null && first != null) {
            if (decorate != null) decorate(first)
            else Image(first, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = alignment)
        }
        // Keep the opaque base beneath the incoming image. Keying each plane
        // keeps its existing texture when it changes from incoming to outgoing.
        val old = outgoing
        val current = shown
        repeat(if (old != null) 2 else 1) { index ->
            val leaving = old != null && index == 0
            val frame = (if (leaving) old else current) ?: return@repeat
            key(frame.url) {
                val layer = Modifier.fillMaxSize().graphicsLayer {
                    alpha = if (leaving) 1f else fade.value
                    compositingStrategy = if (decorate != null) CompositingStrategy.Offscreen
                        else CompositingStrategy.ModulateAlpha
                }
                if (decorate != null) Box(layer) { decorate(frame.painter) }
                else Image(frame.painter, null, layer, contentScale = ContentScale.Crop, alignment = alignment)
            }
        }
    }
}

@Composable
private fun LegacyBufferedArtwork(url: String?, modifier: Modifier, alignment: Alignment, priority: ImagePriority, onReady: (String?) -> Unit = {}, onError: (String, Throwable?) -> Unit = { _, _ -> }) {
    val size = rememberConstraintsSizeResolver()
    val context = LocalPlatformContext.current
    val request = remember(context, url, size, priority) { ImageRequest.Builder(context).data(url).size(size).priority(priority).build() }
    val incoming = rememberAsyncImagePainter(request, contentScale = ContentScale.Crop)
    val status by incoming.state.collectAsState()
    val state = status
    var shown by remember { mutableStateOf<LoadedArtwork?>(null) }
    var outgoing by remember { mutableStateOf<LoadedArtwork?>(null) }
    val fade = remember { Animatable(1f) }
    val reveal = motionSpec<Float>(tween(200))
    LaunchedEffect(url, state) {
        if (url == null) { shown = null; outgoing = null; return@LaunchedEffect }
        val error = state as? AsyncImagePainter.State.Error
        if (error != null && error.result.request.data == url) onError(url, error.result.throwable)
        val ready = state as? AsyncImagePainter.State.Success
        if (ready != null && ready.result.request.data == url && shown?.url != url) {
            outgoing = shown
            fade.snapTo(if (outgoing == null) 1f else 0f)
            shown = LoadedArtwork(url, ready.painter)
            onReady(url)
        }
    }
    if (outgoing != null) LaunchedEffect(shown) {
        fade.animateTo(1f, reveal)
        outgoing = null
    }
    Box(modifier.then(size)) {
        // A true crossfade sends the outgoing plane out as the incoming one arrives: holding it at full alpha stacks both images and flashes.
        // Once the dissolve is over the settled image carries no layer: the hero redraws every scroll frame.
        outgoing?.let { Image(it.painter, null, Modifier.fillMaxSize().graphicsLayer {
            alpha = 1f - fade.value; compositingStrategy = CompositingStrategy.ModulateAlpha
        }, contentScale = ContentScale.Crop, alignment = alignment) }
        shown?.let { Image(it.painter, null,
            if (outgoing == null) Modifier.fillMaxSize()
            else Modifier.fillMaxSize().graphicsLayer {
                alpha = fade.value; compositingStrategy = CompositingStrategy.ModulateAlpha
            }, contentScale = ContentScale.Crop, alignment = alignment) }
    }
}
