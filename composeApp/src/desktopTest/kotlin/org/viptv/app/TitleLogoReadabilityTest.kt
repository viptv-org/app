package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.awt.EventQueue
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.junit.Rule
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.TitleLogo
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.details.SharedTitlePage
import org.viptv.app.features.browse.CatalogCarousel
import org.viptv.app.features.browse.CatalogCarouselLayout
import org.viptv.app.features.home.DesktopHero
import org.viptv.app.features.home.HeroCarousel
import org.viptv.app.features.home.HeroProgress
import org.viptv.app.features.home.HorizonHero
import org.viptv.app.features.home.PhoneHero
import org.viptv.app.features.home.TabletHero
import org.viptv.app.features.home.TvBrowseSummary
import org.viptv.app.features.home.TvHeroSummary
import org.viptv.app.features.player.StartupProgressScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.images.TrimLogo
import org.viptv.app.images.logoMemoryCacheKey
import org.viptv.app.images.logoRequest
import org.viptv.app.images.titleLogoArt
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupStage
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class Surface(val file: String, val width: Int, val height: Int, val television: Boolean = false, val draw: @Composable (Card) -> Unit)

internal val surfaces = listOf(
    Surface("PhoneHero", 390, 480) { PhoneHero(it, {}, {}, false) },
    Surface("TabletHero", 1024, 700) { TabletHero(it, {}, {}, {}, {}, false) },
    Surface("DesktopHero", 1280, 700) { DesktopHero(it, {}, {}) },
    Surface("HorizonHero", 1280, 800) { card ->
        HorizonHero(card, HeroCarousel(card, 0, 1, HeroProgress()) {}, 800.dp, 48.dp, {}, {}, {}) { false }
    },
    Surface("CatalogCarousel", 1280, 700) { card ->
        CatalogCarousel(CatalogCarouselLayout.DoubleFeature, listOf(card), 0, {}, {}, {}, {}, { false })
    },
    Surface("TvHeroSummary", 960, 540, television = true) { TvHeroSummary(it, .5f) },
    Surface("TvBrowseSummary", 960, 540, television = true) { TvBrowseSummary(it, .5f, 254.dp) },
    Surface("PhoneDetailHero", 390, 844) { DetailsScreen(DetailSnapshot(it, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}) },
    Surface("TabletDetailsScreen", 1024, 768) { DetailsScreen(DetailSnapshot(it, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}, tablet = true) },
    Surface("DesktopDetailHero", 1280, 800) { DetailsScreen(DetailSnapshot(it, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}) },
    Surface("BrowserDetailsDialog", 1280, 800) { DetailsScreen(DetailSnapshot(it, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}, browser = true) },
    Surface("TvDetailHero", 960, 540, television = true) { DetailsScreen(DetailSnapshot(it, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}, television = true) },
    Surface("SharedTitlePage", 1280, 800) { SharedTitlePage(DetailSnapshot(it, episodes = emptyList())) {} },
    Surface("StartupProgressScreen", 844, 390) { StartupProgressScreen(StartupProgress(StartupStage.Buffering, 1f, "Buffering"), it, reduceMotion = true) },
)

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class TitleLogoReadabilityTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun card(logo: String?) = Card(MediaIdentity("tt1830", "movie", emptyList()), provider_id = "addon:1", title = "Quiet Harbour",
        badges = emptyList(), logo = logo, description = "A harbour town keeps its lights off.",
        metadata = CardMetadata(year = 2022, runtime_minutes = 49, genres = listOf("Drama")))

    private fun png(draw: Canvas.() -> Unit): ByteArray = Bitmap().use { bitmap ->
        bitmap.allocN32Pixels(640, 180)
        bitmap.erase(0)
        Canvas(bitmap).use(draw)
        Image.makeFromBitmap(bitmap).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes }
    }

    private fun Canvas.box(left: Int, top: Int, right: Int, bottom: Int, colour: Int) =
        Paint().use { paint -> drawRect(Rect.makeLTRB(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()), paint.apply { color = colour }) }

    private fun Canvas.letters(colour: Int, which: IntRange = 0..5, grow: Int = 0) {
        for (letter in which) {
            val left = 20 + letter * 100
            box(left - grow, 20 - grow, left + 20 + grow, 140 + grow, colour)
            box(left + 50 - grow, 20 - grow, left + 70 + grow, 140 + grow, colour)
            box(left - grow, 70 - grow, left + 70 + grow, 90 + grow, colour)
        }
    }

    private val drawings = mapOf(
        "black" to png { letters(BLACK) },
        "darkgrey" to png { letters(0xFF202022.toInt()) },
        "navyred" to png { letters(0xFF0A103C.toInt(), 0..4); letters(0xFFE61E1E.toInt(), 5..5) },
        "white" to png { letters(WHITE) },
        "outlined" to png { letters(BLACK, grow = 6); letters(WHITE) },
        "lightbox" to png { box(0, 0, 640, 180, WHITE); letters(BLACK) },
        "textcolour" to png { letters(Palette.text.toArgb()) },
    )

    private fun url(name: String) = "https://art.test/$name.png"

    private fun withLoader(gate: CompletableDeferred<Unit>? = null, listener: EventListener = object : EventListener() {},
        inline: Boolean = true, block: (ImageLoader) -> Unit) {
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val loader = ImageLoader.Builder(context)
            .apply {
                if (inline) coroutineContext(Dispatchers.Unconfined).fetcherCoroutineContext(Dispatchers.Unconfined)
                    .decoderCoroutineContext(Dispatchers.Unconfined)
            }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(32L * 1024 * 1024).build() }
            .eventListener(listener)
            .components {
                add(Fetcher.Factory<coil3.Uri> { data, options, _ ->
                    Fetcher {
                        gate?.await()
                        val bytes = drawings[data.toString().substringAfterLast('/').removeSuffix(".png")] ?: throw IOException("blocked by the host")
                        SourceFetchResult(coil3.decode.ImageSource(Buffer().write(bytes), options.fileSystem), "image/png", DataSource.NETWORK)
                    }
                })
            }
            .build()
        SingletonImageLoader.setUnsafe(loader)
        try { block(loader) } finally {
            loader.shutdown()
            SingletonImageLoader.setUnsafe(previous)
        }
    }

    private fun load(loader: ImageLoader, request: ImageRequest) = runBlocking { loader.execute(request) } as SuccessResult

    private fun ImageLoader.keepAsSupplied(name: String) {
        val supplied = load(this, logoRequest(PlatformContext.INSTANCE, url(name), art = TrimLogo))
        memoryCache!![logoMemoryCacheKey(url(name))] = MemoryCache.Value(supplied.image)
    }

    private fun Surface.scene(logo: String?) = uiScene(width, height) {
        CompositionLocalProvider(LocalReducedMotion provides true) {
            ViptvTheme(television) { Box(Modifier.fillMaxSize().background(Palette.background)) { draw(card(logo)) } }
        }
    }

    private fun ImageComposeScene.pixels(frame: Int): IntArray = render(frame * FRAME_NANOS).use { image ->
        Bitmap.makeFromImage(image).use { bitmap -> IntArray(bitmap.width * bitmap.height) { bitmap.getColor(it % bitmap.width, it / bitmap.width) } }
    }

    private fun Surface.settled(logo: String?): IntArray = scene(logo).let { scene ->
        try { for (frame in listOf(0, 1, 2, 3, 4, 60, 61, 120)) scene.renderFrame(frame * FRAME_NANOS); scene.pixels(121) } finally { scene.close() }
    }

    private fun assertSamePixels(expected: IntArray, actual: IntArray, what: String) =
        assertEquals(0, expected.indices.count { expected[it] != actual[it] }, "$what: pixels that differ")

    private fun brightness(pixel: Int) = maxOf(pixel shr 16 and 0xFF, pixel shr 8 and 0xFF, pixel and 0xFF)

    @Test @TestTimeout(180) fun readableLogosKeepEveryPixelOnEveryScreen() {
        for (name in listOf("white", "outlined", "lightbox")) for (surface in surfaces) {
            lateinit var supplied: IntArray
            withLoader { loader -> loader.keepAsSupplied(name); supplied = surface.settled(url(name)) }
            withLoader { assertSamePixels(supplied, surface.settled(url(name)), "$name on ${surface.file}") }
        }
    }

    @Test @TestTimeout(180) fun darkLogosOfOneColourTakeTheTextColourOnEveryScreen() {
        for (surface in surfaces) withLoader {
            val expected = surface.settled(url("textcolour"))
            assertTrue(!expected.contentEquals(surface.settled(url("missing"))), "${surface.file} draws the logo")
            for (name in listOf("black", "darkgrey")) for (visit in listOf("first load", "cache")) {
                assertSamePixels(expected, surface.settled(url(name)), "$name from $visit on ${surface.file}")
            }
        }
    }

    @Test @TestTimeout(180) fun aLogoThatLosesTheNameGivesWayToTheTextOnEveryScreen() {
        for (surface in surfaces) withLoader {
            val text = surface.settled(url("missing")).count { brightness(it) > 200 }
            assertTrue(text > 100, "${surface.file} shows the text title for a dead link")
            val first = surface.settled(url("navyred"))
            assertEquals(0, first.count { (it shr 16 and 0xFF) > 200 && (it shr 8 and 0xFF) < 60 }, "${surface.file} hides the artwork")
            assertTrue(abs(first.count { brightness(it) > 200 } - text) <= 200, "${surface.file} shows the text title")
            assertSamePixels(first, surface.settled(url("navyred")), "dark blue and red from the cache on ${surface.file}")
        }
    }

    @Test fun theLoadingScreenKeepsItsStatusUnderATitleThatIsText() = withLoader {
        val screen = surfaces.single { it.file == "StartupProgressScreen" }
        repeat(2) { assertSamePixels(screen.settled(null), screen.settled(url("navyred")), "a lost name on the loading screen") }
    }

    @Test fun theDarkArtworkIsNeverShownWhileItLoads() {
        val gate = CompletableDeferred<Unit>()
        val ground = brightness(Palette.background.toArgb())
        withLoader(gate) {
            val scene = uiScene(400, 160) {
                ViptvTheme { Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TitleLogo(url("black"), "Quiet Harbour", logoModifier = Modifier.size(320.dp, 90.dp)) { Text("Quiet Harbour", fontSize = 40.sp) }
                } }
            }
            try {
                val waiting = List(10) { scene.pixels(it) }
                assertEquals(1, waiting.map { it.contentHashCode() }.distinct().size, "nothing moves while the logo is on its way")
                gate.complete(Unit)
                val arriving = List(30) { scene.pixels(10 + it) }
                for ((frame, pixels) in (waiting + arriving).withIndex()) {
                    assertEquals(0, pixels.count { brightness(it) < ground - 2 }, "frame $frame draws the black artwork")
                    assertTrue(pixels.maxOf(::brightness) > 110, "frame $frame has no readable title")
                }
                assertTrue(arriving.last().count { it == Palette.text.toArgb() } > 1000, "the light logo has arrived")
            } finally { scene.close() }
        }
    }

    @Test fun aLogoIsMeasuredOnceAndOffTheUiThread() {
        val measuredOnUiThread = CopyOnWriteArrayList<Boolean>()
        val listener = object : EventListener() {
            override fun transformStart(request: ImageRequest, input: coil3.Bitmap) { measuredOnUiThread += EventQueue.isDispatchThread() }
        }
        withLoader(listener = listener, inline = false) { loader ->
            requireUiThread()
            load(loader, logoRequest(PlatformContext.INSTANCE, url("black")))
            for (surface in surfaces.take(4)) surface.settled(url("black"))
            load(loader, logoRequest(PlatformContext.INSTANCE, url("black")))
            assertEquals(listOf(false), measuredOnUiThread.toList())
        }
    }

    @Test fun aLogoWhosePixelsCannotBeReadFallsBackToTheTextTitle() {
        val sealed = object : ImageBitmap {
            override val width = 640
            override val height = 180
            override val colorSpace: ColorSpace = ColorSpaces.Srgb
            override val hasAlpha = true
            override val config = ImageBitmapConfig.Gpu
            override fun prepareToDraw() = Unit
            override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) =
                throw IllegalStateException("no pixel access")
        }
        val art = titleLogoArt(sealed)
        assertEquals(1 to 1, art.width to art.height)
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
