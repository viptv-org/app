package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.memory.MemoryCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.junit.Rule
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.TITLE_LOGO_TAG
import org.viptv.app.features.home.DesktopHero
import org.viptv.app.features.home.HeroCarousel
import org.viptv.app.features.home.HeroProgress
import org.viptv.app.features.home.PhoneHero
import org.viptv.app.features.home.TabletHero
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.logoRequest
import org.viptv.app.preview.PreviewData
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, DelicateCoilApi::class)
class HeroLogoTransitionTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private data class FrameSample(
        val frame: Int,
        val redExclMax: Int,
        val greenExclMax: Int,
        val textMax: Int,
        val textCount: Int,
    )

    private val first = PreviewData.hero.copy(
        identity = MediaIdentity("hero-logo-1", "movie", emptyList()),
        title = "First Feature Title",
        landscape = FirstArt,
        poster = null,
        logo = FirstLogo,
    )
    private val second = PreviewData.hero.copy(
        identity = MediaIdentity("hero-logo-2", "movie", emptyList()),
        title = "Second Feature Title",
        landscape = SecondArt,
        poster = null,
        logo = SecondLogo,
    )

    private fun pngBand(width: Int, height: Int, fill: Int, left: Int, top: Int, right: Int, bottom: Int): ByteArray {
        val bmp = Bitmap().apply {
            allocN32Pixels(width, height)
            erase(Color.TRANSPARENT)
        }
        val canvas = Canvas(bmp)
        val paint = Paint().apply { color = fill }
        canvas.drawRect(
            org.jetbrains.skia.Rect.makeLTRB(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()),
            paint,
        )
        canvas.close()
        paint.close()
        val encoded = Image.makeFromBitmap(bmp).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes }
        bmp.close()
        return encoded
    }

    private fun withCachedLoader(
        gates: Map<String, CompletableDeferred<Unit>> = emptyMap(),
        fetches: MutableMap<String, Int> = mutableMapOf(),
        block: (ImageLoader) -> Unit,
    ) {
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val payloads = mapOf(
            FirstArt to pngBand(64, 36, 0xFF1D3B5A.toInt(), 0, 0, 64, 36),
            SecondArt to pngBand(64, 36, 0xFF5A3B1D.toInt(), 0, 0, 64, 36),
            FirstLogo to pngBand(240, 120, 0xFFFF0000.toInt(), 20, 20, 220, 60),
            SecondLogo to pngBand(240, 120, 0xFF00FF00.toInt(), 20, 20, 120, 100),
        )
        val loader = ImageLoader.Builder(context)
            .coroutineContext(Dispatchers.Unconfined)
            .fetcherCoroutineContext(Dispatchers.Unconfined)
            .decoderCoroutineContext(Dispatchers.Unconfined)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(32L * 1024 * 1024).build() }
            .components {
                add(Fetcher.Factory<coil3.Uri> { data, options, _ ->
                    val key = data.toString()
                    val bytes = payloads[key] ?: return@Factory null
                    Fetcher {
                        fetches[key] = (fetches[key] ?: 0) + 1
                        gates[key]?.await()
                        SourceFetchResult(
                            source = coil3.decode.ImageSource(Buffer().write(bytes), options.fileSystem),
                            mimeType = "image/png",
                            dataSource = DataSource.NETWORK,
                        )
                    }
                })
            }
            .build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            block(loader)
        } finally {
            loader.shutdown()
            SingletonImageLoader.setUnsafe(previous)
        }
    }

    private fun sampleRegion(scene: ImageComposeScene, frameIndex: Int, rect: Rect): FrameSample {
        val img = scene.render(frameIndex * 16_666_667L)
        return img.use { skImage ->
            Bitmap.makeFromImage(skImage).use { bmp ->
                val x0 = rect.left.toInt().coerceIn(0, bmp.width)
                val x1 = rect.right.toInt().coerceIn(x0, bmp.width)
                val y0 = rect.top.toInt().coerceIn(0, bmp.height)
                val y1 = rect.bottom.toInt().coerceIn(y0, bmp.height)
                var redExclMax = 0
                var greenExclMax = 0
                var textMax = 0
                var textCount = 0
                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        val c = bmp.getColor(x, y)
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        if (x >= x0 + 165 && y >= y0 + 82) {
                            val redExcess = (r - maxOf(g, b)).coerceAtLeast(0)
                            if (redExcess > redExclMax) redExclMax = redExcess
                        }
                        if (x <= x0 + 135 && y <= y0 + 60) {
                            val greenExcess = (g - maxOf(r, b)).coerceAtLeast(0)
                            if (greenExcess > greenExclMax) greenExclMax = greenExcess
                        }
                        if (b > 90 && abs(r - b) < 25 && abs(g - b) < 25) {
                            textCount++
                            if (b > textMax) textMax = b
                        }
                    }
                }
                FrameSample(frameIndex, redExclMax, greenExclMax, textMax, textCount)
            }
        }
    }

    private fun assertMonotonicCrossfade(samples: List<FrameSample>, label: String, expectNoText: Boolean = true) {
        val trace = samples.joinToString("\n") { s ->
            "f=${s.frame} redExcl=${s.redExclMax} greenExcl=${s.greenExclMax} text=${s.textMax}(${s.textCount})"
        }
        if (expectNoText) {
            assertEquals(emptyList(), samples.filter { it.textCount > 0 }, "$label: fallback text flashed:\n$trace")
        }
        var prevRed = samples.first().redExclMax
        for (s in samples.drop(1)) {
            assertTrue(s.redExclMax <= prevRed + 4, "$label: outgoing logo bounced upward at frame ${s.frame}:\n$trace")
            prevRed = s.redExclMax
        }
        var prevGreen = samples.first().greenExclMax
        for (s in samples.drop(1)) {
            assertTrue(s.greenExclMax >= prevGreen - 4, "$label: incoming logo dipped at frame ${s.frame}:\n$trace")
            prevGreen = s.greenExclMax
        }
        assertTrue(samples.last().greenExclMax > 200, "$label: incoming logo did not reach full opacity:\n$trace")
        assertEquals(0, samples.last().redExclMax, "$label: outgoing logo remained visible:\n$trace")
    }

    @Test
    fun desktopAndWebHeroSlideChangeCrossfadesCachedLogosWithoutFlash() {
        for (browser in listOf(false, true)) {
            val fetches = mutableMapOf<String, Int>()
            withCachedLoader(fetches = fetches) { loader ->
                val context = PlatformContext.INSTANCE
                runBlocking {
                    loader.execute(logoRequest(context, FirstLogo, ImagePriority.Hero))
                    loader.execute(logoRequest(context, SecondLogo, ImagePriority.Prefetch))
                }

                val card: MutableState<Card> = mutableStateOf(first)
                val index = mutableIntStateOf(0)
                val scene = ImageComposeScene(1440, 1000, Density(1f)) {
                    ViptvTheme(pointer = true) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            DesktopHero(
                                card = card.value,
                                open = {},
                                play = {},
                                browser = browser,
                                carousel = HeroCarousel(card.value, index.value, 2, HeroProgress()) {},
                            )
                        }
                    }
                }
                try {
                    var frame = 0
                    repeat(30) { scene.render(frame++ * 16_666_667L).close() }
                    val logoRect = scene.semanticsOwners
                        .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                        .first { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
                        .boundsInRoot

                    val settled = sampleRegion(scene, frame++, logoRect)
                    assertTrue(settled.redExclMax > 200, "settled slide 1 should show red logo: $settled")
                    assertEquals(0, settled.textCount, "settled slide 1 should not draw fallback text: $settled")

                    card.value = second
                    index.value = 1

                    val samples = mutableListOf(settled)
                    repeat(25) { samples += sampleRegion(scene, frame++, logoRect) }
                    assertMonotonicCrossfade(samples, if (browser) "web" else "desktop")
                    assertEquals(1, fetches[FirstLogo], "first logo should hit cache without refetching")
                    assertEquals(1, fetches[SecondLogo], "prefetched second logo should hit cache without refetching")
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun desktopHeroSlideChangeWithUncachedLogoFadesOutgoingMonotonically() {
        val gate = CompletableDeferred<Unit>()
        withCachedLoader(gates = mapOf(SecondLogo to gate)) { loader ->
            val context = PlatformContext.INSTANCE
            runBlocking {
                loader.execute(logoRequest(context, FirstLogo, ImagePriority.Hero))
            }

            val card: MutableState<Card> = mutableStateOf(first)
            val index = mutableIntStateOf(0)
            val scene = ImageComposeScene(1440, 1000, Density(1f)) {
                ViptvTheme(pointer = true) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        DesktopHero(
                            card = card.value,
                            open = {},
                            play = {},
                            browser = false,
                            carousel = HeroCarousel(card.value, index.value, 2, HeroProgress()) {},
                        )
                    }
                }
            }
            try {
                var frame = 0
                repeat(30) { scene.render(frame++ * 16_666_667L).close() }
                val logoRect = scene.semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .first { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
                    .boundsInRoot

                val settled = sampleRegion(scene, frame++, logoRect)
                card.value = second
                index.value = 1

                val samples = mutableListOf(settled)
                repeat(4) { samples += sampleRegion(scene, frame++, logoRect) }
                gate.complete(Unit)
                repeat(25) { samples += sampleRegion(scene, frame++, logoRect) }
                assertMonotonicCrossfade(samples, "desktop-uncached", expectNoText = false)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun reducedMotionAndMidFadeReversalKeepCachedLogosStable() = withCachedLoader { loader ->
        val context = PlatformContext.INSTANCE
        runBlocking {
            loader.execute(logoRequest(context, FirstLogo, ImagePriority.Hero))
            loader.execute(logoRequest(context, SecondLogo, ImagePriority.Prefetch))
        }

        val card: MutableState<Card> = mutableStateOf(first)
        val index = mutableIntStateOf(0)
        val reduced = mutableStateOf(true)
        val scene = ImageComposeScene(1440, 1000, Density(1f)) {
            CompositionLocalProvider(LocalReducedMotion provides reduced.value) {
                ViptvTheme(pointer = true) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        DesktopHero(
                            card = card.value,
                            open = {},
                            play = {},
                            browser = true,
                            carousel = HeroCarousel(card.value, index.value, 2, HeroProgress()) {},
                        )
                    }
                }
            }
        }
        try {
            var frame = 0
            repeat(10) { scene.render(frame++ * 16_666_667L).close() }
            val logoRect = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .first { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
                .boundsInRoot

            card.value = second
            index.value = 1
            val reducedSamples = List(6) { sampleRegion(scene, frame++, logoRect) }
            assertEquals(emptyList(), reducedSamples.filter { it.textCount > 0 }, "reduced motion must not flash fallback text")
            assertTrue(reducedSamples.last().greenExclMax > 200)
            assertEquals(0, reducedSamples.last().redExclMax)

            reduced.value = false
            scene.render(frame++ * 16_666_667L).close()
            card.value = first
            index.value = 0
            repeat(3) { scene.render(frame++ * 16_666_667L).close() }
            card.value = second
            index.value = 1
            val reversalSamples = List(25) { sampleRegion(scene, frame++, logoRect) }
            assertEquals(emptyList(), reversalSamples.filter { it.textCount > 0 }, "mid-fade reversal must not flash fallback text")
            assertTrue(reversalSamples.last().greenExclMax > 200)
            assertEquals(0, reversalSamples.last().redExclMax)
        } finally {
            scene.close()
        }
    }

    @Test
    fun phoneAndTabletHeroSlideChangesDoNotFlashCachedLogos() = withCachedLoader { loader ->
        val context = PlatformContext.INSTANCE
        runBlocking {
            loader.execute(logoRequest(context, FirstLogo, ImagePriority.Hero))
            loader.execute(logoRequest(context, SecondLogo, ImagePriority.Prefetch))
        }

        for (tablet in listOf(false, true)) {
            val card: MutableState<Card> = mutableStateOf(first)
            val index = mutableIntStateOf(0)
            val scene = ImageComposeScene(if (tablet) 1024 else 393, if (tablet) 900 else 852, Density(1f)) {
                ViptvTheme(pointer = false) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        if (tablet) {
                            TabletHero(card.value, {}, {}, {}, {}, false, HeroCarousel(card.value, index.value, 2, HeroProgress()) {})
                        } else {
                            PhoneHero(card.value, {}, {}, false, HeroCarousel(card.value, index.value, 2, HeroProgress()) {})
                        }
                    }
                }
            }
            try {
                var frame = 0
                repeat(20) { scene.render(frame++ * 16_666_667L).close() }
                val logoRect = scene.semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .first { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
                    .boundsInRoot

                card.value = second
                index.value = 1
                val samples = List(25) { sampleRegion(scene, frame++, logoRect) }
                assertEquals(
                    emptyList(),
                    samples.filter { it.textCount > 0 },
                    "${if (tablet) "tablet" else "phone"} hero flashed fallback text during cached logo crossfade",
                )
            } finally {
                scene.close()
            }
        }
    }

    private companion object {
        const val FirstArt = "https://art.test/hero-1.png"
        const val SecondArt = "https://art.test/hero-2.png"
        const val FirstLogo = "https://art.test/logo-1.png"
        const val SecondLogo = "https://art.test/logo-2.png"
    }
}
