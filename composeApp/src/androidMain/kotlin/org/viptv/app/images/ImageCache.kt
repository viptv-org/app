package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher
import okio.Path
import okio.Path.Companion.toPath

internal actual fun imageCacheDirectory(context: PlatformContext): Path? =
    context.cacheDir.resolve("images").absolutePath.toPath()

internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? = null

internal actual val nestedLazyPrefetch: Boolean = true

internal actual fun imageMemoryCacheBytes(): Long = (Runtime.getRuntime().maxMemory() / 8).coerceIn(12L shl 20, 32L shl 20)

internal actual fun logImageFailure(line: String) { android.util.Log.w("VIPTV_IMAGE", line) }
