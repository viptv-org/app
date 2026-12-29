package org.viptv.app.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.isBlankLogo
import org.viptv.app.images.rememberLogoRequest

@Stable
internal class FallbackImage(private val model: Any?, val painter: AsyncImagePainter?, private val state: State<AsyncImagePainter.State>?) {
    val loaded: Boolean
        get() {
            val success = state?.value as? AsyncImagePainter.State.Success ?: return false
            return painter != null && success.result.request.data == data
        }

    val failed: Boolean
        get() {
            if (painter == null) return true
            val error = state?.value as? AsyncImagePainter.State.Error ?: return false
            return error.result.request.data == data
        }

    val readable: Boolean get() = loaded && painter?.isBlankLogo == false

    val gone: Boolean
        get() {
            val error = state?.value as? AsyncImagePainter.State.Error ?: return false
            return painter != null && error.result.request.data == data && error.result.throwable.isGoneArtwork()
        }

    private val data: Any? get() = (model as? ImageRequest)?.data ?: model
}

private val NoImage = FallbackImage(null, null, null)

@Composable
internal fun rememberFallbackImage(model: Any?, contentScale: ContentScale = ContentScale.Fit): FallbackImage {
    if (model == null) return NoImage
    val painter = rememberAsyncImagePainter(model, contentScale = contentScale)
    val state = painter.state.collectAsState()
    return remember(model, painter, state) { FallbackImage(model, painter, state) }
}

@Composable
internal fun rememberCardLogo(url: String?): FallbackImage {
    val address = remember(url) { url?.takeIf { it.isNotBlank() && !GoneArtwork.contains(it) } }
    if (address == null) return NoImage
    val logo = rememberFallbackImage(rememberLogoRequest(address, ImagePriority.Visible))
    val gone = logo.gone
    LaunchedEffect(address, gone) { if (gone) GoneArtwork.record(address) }
    return logo
}

@Composable
internal fun LogoOrName(logo: FallbackImage, title: String, logoModifier: Modifier, alignment: Alignment, name: @Composable () -> Unit) {
    val painter = logo.painter.takeIf { logo.readable }
    if (painter != null) Image(painter, title, logoModifier, contentScale = ContentScale.Fit, alignment = alignment) else name()
}

// The image needs a bounded imageModifier: an unsized painter never measures, so it never loads.
@Composable
internal fun ImageWithFallback(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    imageModifier: Modifier = Modifier.fillMaxSize(),
    contentScale: ContentScale = ContentScale.Fit,
    alignment: Alignment = Alignment.Center,
    alpha: Float = 1f,
    contentAlignment: Alignment = Alignment.Center,
    fallback: @Composable BoxScope.() -> Unit,
) {
    val image = rememberFallbackImage(model, contentScale)
    Box(modifier, contentAlignment = contentAlignment) {
        if (!image.loaded) fallback()
        image.painter?.let {
            Image(it, contentDescription, imageModifier, alignment = alignment, contentScale = contentScale, alpha = alpha)
        }
    }
}
