package org.viptv.app.images

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import coil3.Bitmap
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Size
import coil3.transform.Transformation

internal object TrimLogo : Transformation() {
    override val cacheKey = "viptv-transparent-logo-bounds-v1"
    override suspend fun transform(input: Bitmap, size: Size): Bitmap = trimLogoBitmap(input)
}
internal expect fun trimLogoBitmap(input: Bitmap): Bitmap
internal const val LOGO_MAX_WIDTH = 1024
internal const val LOGO_MAX_HEIGHT = 384

internal fun logoMemoryCacheKey(
    url: String,
    width: Int = LOGO_MAX_WIDTH,
    height: Int = LOGO_MAX_HEIGHT,
): MemoryCache.Key = MemoryCache.Key("viptv-logo:$url:${width}x${height}:${TrimLogo.cacheKey}")

internal fun logoRequest(
    context: PlatformContext,
    url: String?,
    priority: ImagePriority = ImagePriority.Hero,
    width: Int = LOGO_MAX_WIDTH,
    height: Int = LOGO_MAX_HEIGHT,
): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .size(width, height)
        .precision(Precision.INEXACT)
        .transformations(TrimLogo)
        .priority(priority)
        .apply { url?.takeIf { it.isNotBlank() }?.let { memoryCacheKey(logoMemoryCacheKey(it, width, height)) } }
        .build()

internal fun cachedLogoPainter(
    context: PlatformContext,
    url: String?,
    width: Int = LOGO_MAX_WIDTH,
    height: Int = LOGO_MAX_HEIGHT,
): Painter? {
    val clean = url?.takeIf { it.isNotBlank() } ?: return null
    val cached = SingletonImageLoader.get(context).memoryCache?.get(logoMemoryCacheKey(clean, width, height)) ?: return null
    return cached.image.asPainter(context)
}

@Composable
internal fun rememberLogoRequest(url: String?, priority: ImagePriority = ImagePriority.Hero): ImageRequest {
    val context = LocalPlatformContext.current
    return remember(context, url, priority) { logoRequest(context, url, priority) }
}

internal data class LogoBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
internal fun logoBounds(width: Int, height: Int, alpha: (Int, Int) -> Int): LogoBounds? {
    if (width <= 0 || height <= 0 || width.toLong() * height > 2_000_000) return null
    var left = width; var top = height; var right = -1; var bottom = -1
    for (y in 0 until height) for (x in 0 until width) if (alpha(x, y) > 2) {
        left = minOf(left, x); top = minOf(top, y); right = maxOf(right, x); bottom = maxOf(bottom, y)
    }
    return if (right < left || (left == 0 && top == 0 && right == width - 1 && bottom == height - 1)) null
        else LogoBounds(left, top, right + 1, bottom + 1)
}
