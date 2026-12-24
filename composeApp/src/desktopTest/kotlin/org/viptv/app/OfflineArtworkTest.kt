package org.viptv.app

import org.viptv.app.connection.ViptvClientIdentity
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DOWNLOAD_PROBE_VERSION
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.entry.UnavailableProfileAlpha
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.restore
import org.viptv.app.theme.ViptvTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.TimeSource

@OptIn(ExperimentalComposeUiApi::class)
class OfflineArtworkTest {
    @get:Rule val uiThread = UiThreadRule()

    @Test fun everyImageShownOnlineIsStillShownOfflineOnDownloadsAndTheProfilePicker() = runBlocking<Unit> {
        val cache = Files.createTempDirectory("viptv-offline-art")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val served = ConcurrentHashMap<String, Int>()
        val inks = mapOf("/avatar.png" to AvatarInk, "/avatar-2.png" to SecondAvatarInk, "/still.png" to StillInk, "/poster.png" to PosterInk)
        server.createContext("/") { exchange ->
            val ink = inks[exchange.requestURI.path]
            served.merge(exchange.requestURI.path, 1, Int::plus)
            if (ink == null) { exchange.sendResponseHeaders(404, -1); exchange.close(); return@createContext }
            val body = png(ink)
            exchange.responseHeaders.add("content-type", "image/png")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val origin = "http://127.0.0.1:${server.address.port}"
        ViptvClientIdentity.registerServer(origin)
        val me = Profile("p1", "Me", null, avatarUrl = "$origin/avatar.png")
        val other = Profile("p2", "Other", null, avatarUrl = "$origin/avatar-2.png")
        val episode = FakeDownloads.episode(1, 1).copy(landscape = "$origin/still.png")
        val movie = FakeDownloads.movie().copy(poster = "$origin/poster.png")
        val book = Json.encodeToString(DownloadBook(listOf(
            DownloadRecord(downloadId(me.id, episode), me.id, episode, "Severance", DownloadState.Completed, 1, 1, addedAtMillis = FakeDownloads.NOW, probeVersion = DOWNLOAD_PROBE_VERSION),
            DownloadRecord(downloadId(me.id, movie), me.id, movie, null, DownloadState.Completed, 1, 1, addedAtMillis = FakeDownloads.NOW, probeVersion = DOWNLOAD_PROBE_VERSION))))
        val store = MemoryStore(SavedRemoteSession(origin, "r1"))
        val scopes = mutableListOf<CoroutineScope>()
        fun controller(network: DownloadNetwork): ApplicationController {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
            val engine = DownloadEngine(BookFiles(book), HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }),
                MutableStateFlow(network), scope, clock = { FakeDownloads.NOW })
            return ApplicationController(scope, store, downloads = engine)
        }
        val previousCache = System.getProperty("viptv.imageCacheDirectory")
        System.setProperty("viptv.imageCacheDirectory", cache.toString())
        try {
            val online = controller(DownloadNetwork.Unmetered)
            online.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = me.id, profiles = listOf(me, other))
            awaitState { store.last != null }
            val downloadsInks = listOf(AvatarInk, StillInk, PosterInk)
            val pickerInks = listOf(AvatarInk, SecondAvatarInk)
            for (layout in Layouts) {
                render(online, layout, downloadsInks, "online Downloads at $layout")
                online.mutable.value = online.mutable.value.copy(screen = Screen.Profiles)
                render(online, layout, pickerInks, "the online profile picker at $layout")
                online.mutable.value = online.mutable.value.copy(screen = Screen.Downloads)
            }
            server.stop(0)
            val requestsOnline = served.toMap()

            val coldOffline = controller(DownloadNetwork.None)
            coldOffline.restore()
            withTimeout(WAIT_TIMEOUT) { coldOffline.state.first { it.screen == Screen.Downloads && it.offline && it.lastProfile != null } }
            val midSession = controller(DownloadNetwork.None)
            midSession.mutable.value = ApplicationState(screen = Screen.Profiles, selectedProfile = me.id, profiles = listOf(me, other), offline = true)
            for (layout in Layouts) {
                render(coldOffline, layout, downloadsInks, "offline Downloads at $layout")
                render(midSession, layout, listOf(AvatarInk, dimmed(SecondAvatarInk)), "the offline profile picker at $layout")
            }
            assertTrue(requestsOnline == served.toMap(), "offline images came from the disk cache, not the server: $requestsOnline vs $served")
        } finally {
            if (previousCache == null) System.clearProperty("viptv.imageCacheDirectory") else System.setProperty("viptv.imageCacheDirectory", previousCache)
            server.stop(0)
            scopes.forEach { it.cancel() }
            cache.toFile().deleteRecursively()
        }
    }

    private suspend fun render(controller: ApplicationController, layout: Pair<Int, Int>, inks: List<Int>, what: String) {
        val context = PlatformContext.INSTANCE
        SingletonImageLoader.reset()
        val scene = ImageComposeScene(layout.first, layout.second, Density(1f)) {
            ViptvTheme(true) { App(providedController = controller, manageControllerLifecycle = false) }
        }
        try {
            var missing: List<Int> = inks
            val deadline = TimeSource.Monotonic.markNow() + WAIT_TIMEOUT
            var frame = 0L
            while (!deadline.hasPassedNow()) {
                val shot = scene.render(frame++ * FRAME_NANOS).use { image -> Bitmap.makeFromImage(image) }
                missing = inks.filter { ink -> count(shot, ink) < 20 }
                if (missing.isEmpty()) return
                delay(2)
            }
            fail("$what shows a placeholder where an image was: missing ${missing.map { Integer.toHexString(it) }}")
        } finally {
            scene.close()
            runCatching { SingletonImageLoader.get(context).shutdown() }
            SingletonImageLoader.reset()
        }
    }

    private fun count(pixels: Bitmap, colour: Int): Int {
        var found = 0
        for (y in 0 until pixels.height step 2) for (x in 0 until pixels.width step 2) if (near(pixels.getColor(x, y), colour)) found++
        return found
    }

    private class MemoryStore(private val saved: SavedRemoteSession) : RemoteSessionStore {
        @Volatile var last: Profile? = null
        override suspend fun read(): SavedRemoteSession? = saved
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() { last = null }
        override suspend fun lastProfile() = last
        override suspend fun saveLastProfile(profile: Profile) { last = profile }
    }

    private class BookFiles(private var book: String?) : DownloadFiles {
        override fun size(name: String) = 1L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private fun near(a: Int, b: Int) = (0..16 step 8).all { shift -> kotlin.math.abs((a shr shift and 0xFF) - (b shr shift and 0xFF)) <= 3 }

    private companion object {
        val Layouts = listOf(390 to 844, 1280 to 800)
        val AvatarInk = 0xFFE01090.toInt()
        val SecondAvatarInk = 0xFF2090E0.toInt()
        val StillInk = 0xFF10D040.toInt()
        val PosterInk = 0xFFE0C010.toInt()
        val Background = 0xFF0B0B0C.toInt()

        fun dimmed(ink: Int): Int = (0..16 step 8).fold(0xFF shl 24) { colour, shift ->
            val channel = ((ink shr shift and 0xFF) * UnavailableProfileAlpha + (Background shr shift and 0xFF) * (1 - UnavailableProfileAlpha)).toInt()
            colour or (channel shl shift)
        }

        fun png(colour: Int): ByteArray {
            val image = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, colour)
            return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        }
    }
}
