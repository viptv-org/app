package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import okio.Buffer
import okio.Path
import okio.Path.Companion.toPath
import org.viptv.app.resources.Res

internal actual fun imageCacheDirectory(context: PlatformContext): Path? {
    System.getProperty("viptv.imageCacheDirectory")?.let { return it.toPath() }
    if (java.lang.Boolean.getBoolean("viptv.disableImageDiskCache")) return null

    val base = when {
        System.getProperty("os.name").startsWith("Windows") -> System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")
        System.getProperty("os.name").startsWith("Mac") -> System.getProperty("user.home") + "/Library/Caches"
        else -> System.getenv("XDG_CACHE_HOME") ?: System.getProperty("user.home") + "/.cache"
    }
    return "$base/viptv-experiment/images".toPath()
}

internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? {
    if (System.getProperty("org.graalvm.nativeimage.imagecode") != "runtime") return null
    val network = artworkNetworkFetcher()
    return Fetcher.Factory { data, options, loader ->
        if (data.scheme != "resource") return@Factory network.create(data, options, loader)
        val path = data.path?.removePrefix("/") ?: return@Factory null
        val root = "composeResources/org.viptv.app.resources/"
        if (!path.startsWith(root) || ".." in path.split('/')) return@Factory null
        Fetcher {
            val bytes = Res.readBytes(path.removePrefix(root))
            SourceFetchResult(ImageSource(Buffer().write(bytes), options.fileSystem), null, DataSource.MEMORY)
        }
    }
}

internal actual val nestedLazyPrefetch: Boolean = true

internal actual fun imageMemoryCacheBytes(): Long = DefaultImageMemoryCacheBytes

internal actual fun logImageFailure(line: String) = System.err.println(line)
