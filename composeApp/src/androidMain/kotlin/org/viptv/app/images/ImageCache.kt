package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher
import okio.Path
import okio.Path.Companion.toPath

internal actual fun imageCacheDirectory(context: PlatformContext): Path? =
    context.cacheDir.resolve("images").absolutePath.toPath()

<<<<<<< HEAD
internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? = null

internal actual val nestedLazyPrefetch: Boolean = true
=======
internal actual fun imageMemoryCacheBytes(): Long = DefaultImageMemoryCacheBytes
>>>>>>> origin/edge
