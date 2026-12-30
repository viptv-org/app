package org.viptv.app

import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.connection.ViptvClientIdentity
import org.viptv.app.features.home.BufferedArtwork
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.images.DriveLetterFileUriMapper
import org.viptv.app.images.blurredArtwork
import org.viptv.app.images.buildImageLoader
import org.viptv.app.images.publicArtworkUrl
import org.viptv.app.images.runtimeBlurSource
import org.viptv.app.images.sizedArtwork
import kotlin.test.*

class PublicArtworkTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun publicLogosUseOneEncodedAlphaPreservingProxyAcrossPlatforms() {
        val original = "https://images.metahub.space/logo/medium/tt123/img"
        val result = Url(publicArtworkUrl(original))
        assertEquals("wsrv.nl", result.host)
        assertEquals(original, result.parameters["url"])
        assertEquals("webp", result.parameters["output"])
        assertNull(result.parameters["bg"])
        assertEquals(result.toString(), publicArtworkUrl(result.toString()))
    }
    @Test fun privateSignedAndLocalAssetsNeverLeaveTheirOriginalTransport() {
        listOf("https://192.168.88.14:18451/api/images/simkl/posters/a_m.webp",
            "/api/images/simkl/posters/a_m.webp", "file:///tmp/logo.png",
            "https://custom-addon.example/logo/token", "https://images.metahub.space/logo?token=private",
            "https://user:password@images.metahub.space/logo", "https://images.metahub.space:8443/logo",
            "https://images.metahub.space.evil.example/logo").forEach { assertEquals(it, publicArtworkUrl(it)) }
    }

    @Test fun windowsDriveLetterFileUrisGainTheEmptyAuthorityCoilNeeds() {
        val mapper = DriveLetterFileUriMapper()
        val options = Options(PlatformContext.INSTANCE)
        assertEquals("file:///D:/a/app/art.jpg", mapper.map("file:/D:/a/app/art.jpg", options).toString())
        listOf("file:///D:/a/app/art.jpg", "file:/tmp/art.jpg", "file:///tmp/art.jpg", "https://host.example/a.jpg", "/tmp/art.jpg")
            .forEach { assertNull(mapper.map(it, options), it) }
    }

    @Test fun serverProxiedArtIsSizedForTheSlot() {
        val inner = "https://simkl.in/posters/20/204275190b49d24215_m.webp"
        val sized = Url(assertNotNull(sizedArtwork("https://wsrv.nl/?url=$inner&q=90", 341, 512)))
        assertEquals("wsrv.nl", sized.host)
        assertEquals(inner, sized.parameters["url"])
        assertEquals("341", sized.parameters["w"])
        assertEquals("512", sized.parameters["h"])
        assertEquals("cover", sized.parameters["fit"])
        assertNull(sized.parameters["blur"])
        val encoded = Url(assertNotNull(sizedArtwork("https://wsrv.nl/?url=${inner.encodeURLParameter()}", 341, 512)))
        assertEquals(inner, encoded.parameters["url"])
    }

    @Test fun resizingServerProxiedArtKeepsTheServersParameters() {
        val inner = "https://image.tmdb.org/t/p/original/a.jpg"
        val sized = Url(assertNotNull(sizedArtwork("https://wsrv.nl/?url=$inner&w=200&h=300&dpr=2&blur=8&fit=contain&bg=black&output=png", 341, 512)))
        assertEquals(inner, sized.parameters["url"])
        assertEquals("341", sized.parameters["w"]); assertEquals("512", sized.parameters["h"])
        assertEquals("8", sized.parameters["blur"], "a server-blurred backdrop stays blurred")
        assertEquals("contain", sized.parameters["fit"]); assertEquals("black", sized.parameters["bg"])
        assertEquals("png", sized.parameters["output"])
        assertNull(sized.parameters["dpr"], "the slot size is already in device pixels")
        assertEquals(listOf("341"), sized.parameters.getAll("w"))
        assertEquals(listOf("12"), Url(assertNotNull(blurredArtwork("https://wsrv.nl/?url=$inner&blur=8", 1280, 720, 12)))
            .parameters.getAll("blur"))
    }

    @Test fun resizingKeepsTheSameArtworkCacheAddressIncludingParameterOrder() {
        val source = "https://image.tmdb.org/t/p/original/a.jpg"
        val base = "https://wsrv.nl/?url=${source.encodeURLParameter()}"
        assertEquals("$base&w=341&h=512&fit=cover&we=1&output=webp&q=82", sizedArtwork(source, 341, 512))
        val server = "$base&q=90&h=300&blur=4&dpr=2&bg=%23ab7890&w=200&fit=contain"
        assertEquals("$base&q=90&h=512&blur=4&bg=%23ab7890&w=341&fit=contain&we=1&output=webp",
            sizedArtwork(server, 341, 512))
        assertEquals("$base&q=90&h=512&bg=%23ab7890&w=341&fit=contain&we=1&output=webp&blur=12",
            blurredArtwork(server, 341, 512, 12))
    }

    @Test fun unencodedSourceQueryStringsStayWithTheSource() {
        val inner = "https://art.example/a.jpg?k=1&j=2"
        val sized = Url(assertNotNull(sizedArtwork("https://wsrv.nl/?url=$inner&blur=4&q=90", 341, 512)))
        assertEquals(inner, sized.parameters["url"])
        assertEquals("4", sized.parameters["blur"]); assertEquals("90", sized.parameters["q"])
        assertNull(sized.parameters["j"])
        val encoded = Url(assertNotNull(sizedArtwork("https://wsrv.nl/?url=${inner.encodeURLParameter()}&blur=4", 341, 512)))
        assertEquals(inner, encoded.parameters["url"])
    }

    @Test fun smallSimklSourcesAskForTheLargestSizeOfTheirShape() {
        fun inner(url: String) = Url(assertNotNull(sizedArtwork(url, 1280, 720))).parameters["url"]
        assertEquals("https://simkl.in/fanart/20/20178851e05e4c247e_medium.webp",
            inner("https://wsrv.nl/?url=https://simkl.in/fanart/20/20178851e05e4c247e_w.webp"))
        assertEquals("https://simkl.in/fanart/20/20178851e05e4c247e_medium.webp",
            inner("https://simkl.in/fanart/20/20178851e05e4c247e_mobile.webp"))
        assertEquals("https://simkl.in/posters/20/204275190b49d24215_m.webp",
            inner("https://simkl.in/posters/20/204275190b49d24215_c.webp"))
        assertEquals("https://simkl.in/episodes/12/abcdef_w.webp", inner("https://simkl.in/episodes/12/abcdef_m.webp"))
        assertEquals("https://simkl.in/posters/20/204275190b49d24215_m.webp",
            inner("https://simkl.in/posters/20/204275190b49d24215_m.webp"))
        assertEquals("https://simkl.in/posters/20/204275190b49d24215_w.webp",
            inner("https://simkl.in/posters/20/204275190b49d24215_w.webp"))
    }

    @Test fun artTheServiceCannotFetchStaysUnchanged() {
        listOf("https://192.168.88.14:18451/api/images/simkl/posters/a_m.webp", "https://custom-addon.example/poster",
            "https://wsrv.nl/?w=10", "https://wsrv.nl/?url=/api/images/simkl/posters/a_m.webp")
            .forEach { assertEquals(it, sizedArtwork(it, 341, 512)) }
        assertNull(sizedArtwork(" ", 341, 512))
    }

    @Test fun serverProxiedBackdropsAreBlurredByTheService() {
        val inner = "https://simkl.in/episodes/12/abcdef_w.webp"
        val blurred = Url(assertNotNull(blurredArtwork("https://wsrv.nl/?url=$inner", 1280, 720, blur = 12)))
        assertEquals(inner, blurred.parameters["url"])
        assertEquals("12", blurred.parameters["blur"])
        assertEquals("1280", blurred.parameters["w"])
        assertEquals("12", Url(assertNotNull(blurredArtwork("https://image.tmdb.org/t/p/original/a.jpg", 1280, 720, 12)))
            .parameters["blur"])
    }

    @Test fun backdropsTheServiceCannotBlurAskForTheRuntimeBlur() {
        listOf(null, "", "https://custom-addon.example/background", "https://wsrv.nl/?w=10",
            "/api/images/simkl/fanart/a_medium.webp").forEach { assertNull(blurredArtwork(it, 1280, 720, 12), "$it") }
    }

    @Test fun proxiedArtworkAsksTheBackendForTheSlotsWidthOnly() {
        ViptvClientIdentity.registerServer(ACTIVE)
        assertEquals("/api/images/simkl/posters/20/a_m.webp?w=340", sizedArtwork("/api/images/simkl/posters/20/a_m.webp", 340, 510))
        assertEquals("/api/images/simkl/posters/20/a_m.webp?w=342", sizedArtwork("/api/images/simkl/posters/20/a_m.webp", 341, 512))
        assertEquals("$ACTIVE/api/images/simkl/posters/20/a_m.webp?w=400",
            sizedArtwork("$ACTIVE/api/images/simkl/posters/20/a_m.webp", 200, 600), "a cropped poster needs its height's width")
        assertEquals("$ACTIVE/api/images/simkl/fanart/20/a_medium.webp?w=1280",
            sizedArtwork("$ACTIVE/api/images/simkl/fanart/20/a_medium.webp", 1280, 720))
        assertEquals("/api/images/simkl/episodes/12/a_w.webp?w=3840", sizedArtwork("/api/images/simkl/episodes/12/a_w.webp", 9000, 100))
        assertEquals("/api/images/simkl/episodes/12/a_w.webp?w=1", sizedArtwork("/api/images/simkl/episodes/12/a_w.webp", 0, 0))
    }

    @Test fun proxiedArtworkOutsideTheActiveOriginOrAlreadyQueriedStaysUnchanged() {
        ViptvClientIdentity.registerServer(ACTIVE)
        listOf("https://foreign.example/api/images/simkl/posters/20/a_m.webp", "$ACTIVE/api/images/simkl/posters/20/a_m.webp?w=90",
            "$ACTIVE/api/images/clearlogo/v1/tt1.png", "/api/images/simkl/other/a_m.webp", "/api/images/simkl/fanart/a_medium.webp#x")
            .forEach { assertEquals(it, sizedArtwork(it, 341, 512)); assertEquals(it, runtimeBlurSource(it)) }
    }

    @Test fun runtimeBlurredProxyArtworkLoadsATinyVariant() {
        ViptvClientIdentity.registerServer(ACTIVE)
        assertEquals("$ACTIVE/api/images/simkl/fanart/20/a_medium.webp?w=48", runtimeBlurSource("$ACTIVE/api/images/simkl/fanart/20/a_medium.webp"))
        assertEquals("https://image.tmdb.org/t/p/original/a.jpg", runtimeBlurSource("https://image.tmdb.org/t/p/original/a.jpg"))
        assertNull(runtimeBlurSource(null))
    }

    @Test fun everyProxiedArtworkRequestIsFetchedAtItsDecodeWidth() = runBlocking {
        ViptvClientIdentity.registerServer(ACTIVE)
        val fetched = RecordedList<String>()
        val context = PlatformContext.INSTANCE
        val loader = buildImageLoader(context, null, networkFetcher = Fetcher.Factory { data: coil3.Uri, _, _ ->
            Fetcher { fetched += data.toString(); ImageFetchResult(Bitmap().apply { allocN32Pixels(4, 4) }.asImage(), false, DataSource.NETWORK) }
        })
        try {
            val hero = "$ACTIVE/api/images/simkl/fanart/20/hero_medium.webp"
            loader.execute(ImageRequest.Builder(context).data(hero).size(2560, 1080).memoryCachePolicy(CachePolicy.DISABLED).build())
            loader.execute(ImageRequest.Builder(context).data("$hero?w=48").size(2560, 1080).memoryCachePolicy(CachePolicy.DISABLED).build())
            val foreign = "https://foreign.example/api/images/simkl/fanart/20/hero_medium.webp"
            loader.execute(ImageRequest.Builder(context).data(foreign).size(2560, 1080).memoryCachePolicy(CachePolicy.DISABLED).build())
            assertEquals(listOf("$hero?w=2560", "$hero?w=48", foreign), fetched)
        } finally { loader.shutdown() }
    }

    @OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
    @Test fun heroArtworkIsFetchedAtItsSlotWidthTimesDensity() = runBlocking {
        ViptvClientIdentity.registerServer(ACTIVE)
        val fetched = RecordedList<String>()
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val loader = buildImageLoader(context, null, networkFetcher = Fetcher.Factory { data: coil3.Uri, _, _ ->
            Fetcher { fetched += data.toString(); ImageFetchResult(Bitmap().apply { allocN32Pixels(4, 4) }.asImage(), false, DataSource.NETWORK) }
        }).newBuilder().coroutineContext(Dispatchers.Unconfined).fetcherCoroutineContext(Dispatchers.Unconfined)
            .decoderCoroutineContext(Dispatchers.Unconfined).build()
        SingletonImageLoader.setUnsafe(loader)
        val hero = "$ACTIVE/api/images/simkl/fanart/20/slot_medium.webp"
        try {
            val scene = uiScene(1400, 800, Density(2f)) {
                ViptvTheme(true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                    BufferedArtwork(hero, Modifier.size(640.dp, 360.dp))
                } }
            }
            try { scene.awaitRender(what = "the hero request") { fetched.isNotEmpty() } } finally { scene.close() }
            assertEquals(listOf("$hero?w=1280"), fetched.distinct())
        } finally { loader.shutdown(); SingletonImageLoader.setUnsafe(previous) }
    }

    private companion object { const val ACTIVE = "https://active-artwork.example" }
}
