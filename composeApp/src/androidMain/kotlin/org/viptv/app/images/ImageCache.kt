package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher
import kotlin.time.Duration.Companion.milliseconds
import okio.Path
import okio.Path.Companion.toPath

internal actual fun imageCacheDirectory(context: PlatformContext): Path? =
    context.cacheDir.resolve("images").absolutePath.toPath()

internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? {
    // Leave room for the backdrop and transparent logo. Keep the grace
    // period short so a slow artwork host never stalls the poster rows.
    val requests = ImageFetchGate(slots = 6, heroReserve = 2, heroHeadStart = 120.milliseconds)
    val network = artworkNetworkFetcher()
    return GatedFetcherFactory(requests) { network }
}

internal actual val nestedLazyPrefetch: Boolean = true

internal actual fun imageMemoryCacheBytes(): Long = (Runtime.getRuntime().maxMemory() / 8).coerceIn(12L shl 20, 32L shl 20)

internal actual fun logImageFailure(line: String) { android.util.Log.w("VIPTV_IMAGE", line) }
