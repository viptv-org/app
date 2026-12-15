package org.viptv.app.images

import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window
import okio.Path
import io.ktor.client.fetch.RequestInit

internal actual fun imageCacheDirectory(context: PlatformContext): Path? = null

internal actual fun prioritizedNetworkFetcher(): Fetcher.Factory<Uri>? {
    val high = KtorNetworkFetcherFactory(httpClient = { prioritizedClient("high") })
    val low = KtorNetworkFetcherFactory(httpClient = { prioritizedClient("low") })
    return GatedFetcherFactory(ImageFetchGate()) { if (it == ImagePriority.Hero) high else low }
}

internal actual val nestedLazyPrefetch: Boolean = false

private fun prioritizedClient(priority: String): HttpClient =
    HttpClient(Js) { engine { configureRequest { setFetchPriority(this, priority) } } }

private fun setFetchPriority(init: RequestInit, priority: String): Unit = js("init.priority = priority")

internal actual fun imageMemoryCacheBytes(): Long =
    if (window.navigator.maxTouchPoints > 0) TouchBrowserImageMemoryCacheBytes else DefaultImageMemoryCacheBytes

internal const val TouchBrowserImageMemoryCacheBytes = 24L * 1024 * 1024
