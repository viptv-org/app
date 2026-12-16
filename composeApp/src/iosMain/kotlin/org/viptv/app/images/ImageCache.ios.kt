package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher
import okio.Path

internal actual fun imageCacheDirectory(context: PlatformContext): Path? = null

internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? = null

internal actual val nestedLazyPrefetch: Boolean = true

internal actual fun imageMemoryCacheBytes(): Long = DefaultImageMemoryCacheBytes

internal actual fun logImageFailure(line: String) = println(line)
