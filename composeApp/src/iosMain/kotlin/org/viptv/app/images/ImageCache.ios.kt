package org.viptv.app.images

import coil3.PlatformContext
import okio.Path

internal actual fun imageCacheDirectory(context: PlatformContext): Path? = null

internal actual fun imageMemoryCacheBytes(): Long = DefaultImageMemoryCacheBytes
