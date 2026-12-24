package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSLog
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask

internal actual fun imageCacheDirectory(context: PlatformContext): Path? {
    val caches = NSFileManager.defaultManager.URLsForDirectory(NSCachesDirectory, NSUserDomainMask).firstOrNull() as? NSURL
        ?: return null
    return caches.URLByAppendingPathComponent("images")?.path?.toPath()
}

internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? = null

internal actual val nestedLazyPrefetch: Boolean = true

internal actual fun imageMemoryCacheBytes(): Long = DefaultImageMemoryCacheBytes

internal actual fun logImageFailure(line: String) { NSLog("%@", line) }
