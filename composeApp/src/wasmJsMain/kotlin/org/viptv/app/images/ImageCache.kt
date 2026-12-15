package org.viptv.app.images

import coil3.PlatformContext
import kotlinx.browser.window
import okio.Path

internal actual fun imageCacheDirectory(context: PlatformContext): Path? = null

internal actual fun imageMemoryCacheBytes(): Long =
    if (window.navigator.maxTouchPoints > 0) TouchBrowserImageMemoryCacheBytes else DefaultImageMemoryCacheBytes

internal const val TouchBrowserImageMemoryCacheBytes = 24L * 1024 * 1024
