package org.viptv.app.images

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import coil3.ImageLoader
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ArtworkConnectivityTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val server = ServerSocket(0)
    private val requests = AtomicInteger()
    private val url get() = "http://127.0.0.1:${server.localPort}/poster.png"

    @Before fun alwaysOnVpnWithoutInternetCapability() {
        shadowOf(context).grantPermissions(android.Manifest.permission.ACCESS_NETWORK_STATE)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val vpn = ShadowNetworkCapabilities.newInstance()
        shadowOf(vpn).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        listOf(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED, NetworkCapabilities.NET_CAPABILITY_TRUSTED,
            NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .forEach { shadowOf(vpn).addCapability(it) }
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, vpn)
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val head = ByteArray(4096).let { String(it, 0, socket.getInputStream().read(it).coerceAtLeast(0)) }
                    // Other local tools probe fresh localhost ports; only the image request counts.
                    if (head.startsWith("GET /poster.png ")) requests.incrementAndGet()
                    socket.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
    }

    @After fun close() = server.close()

    private fun load(loader: ImageLoader) = runBlocking {
        loader.execute(ImageRequest.Builder(context).data(url).memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build())
            .also { loader.shutdown() }
    }

    @Test fun coilsPlatformCheckTreatsThisNetworkAsOffline() {
        val result = load(ImageLoader.Builder(context).components { add(KtorNetworkFetcherFactory()) }.build())
        assertTrue(result is ErrorResult)
        assertEquals("Coil's own connectivity check must refuse to fetch on this network", 0, requests.get())
    }

    @Test fun theAppLoaderStillFetchesArtwork() {
        val result = load(buildImageLoader(context, diagnostics = null))
        assertTrue(result is ErrorResult)
        assertEquals("the app's loader must reach the network whatever the platform connectivity state", 1, requests.get())
    }
}
