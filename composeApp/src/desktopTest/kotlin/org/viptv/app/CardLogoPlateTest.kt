package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.components.ShowBackgrounds
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(120)
class CardLogoPlateTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Kind(val name: String, val television: Boolean, val width: Int, val draw: @Composable (Card, Modifier) -> Unit)

    private val tv = Kind("TV", true, 384) { card, modifier -> TvCatalogCard(card, 1f, false, modifier, focused = {}, open = {}) }
    private val kinds = listOf(tv, Kind("phone and desktop", false, 240) { card, modifier -> MediaCard(card, width = 240, open = {}, modifier = modifier) })

    @Test fun aPlateWithALogoCarriesNoTitle() = everyCard { kind, focused ->
        missing(still, poster)
        val one = art(kind, episode("Harbour Lights", logo = logo, year = 2031), focused)
        val other = art(kind, episode("Quiet Orchard", logo = logo, year = 2032), focused)
        assertTrue(one.logoPixels() > SEEN, "the logo is on the plate")
        assertContentEquals(one.pixels, other.pixels, "the title is drawn under the logo")
    }

    @Test fun aPlateWithoutALogoCarriesTheTitle() = everyCard { kind, focused ->
        missing(still, poster)
        val one = art(kind, episode("Harbour Lights"), focused)
        val other = art(kind, episode("Quiet Orchard"), focused)
        assertEquals(0, one.logoPixels(), "no logo is drawn")
        assertFalse(one.pixels.contentEquals(other.pixels), "the title is on the plate")
    }

    @Test fun aLogoThatIsMissingLeavesTheSamePlateAsNoLogo() = everyCard { kind, focused ->
        missing(still, poster, logo)
        val none = art(kind, episode(), focused)
        val gone = art(kind, episode(logo = logo), focused)
        assertContentEquals(none.pixels, gone.pixels, "a missing logo changes the plate")
        assertEquals(1, requests(logo), "the missing logo is asked once")
        art(kind, episode(logo = logo), focused)
        assertEquals(1, requests(logo), "a logo that answered 404 is asked again on the next visit")
    }

    @Test fun aLogoOverAFallbackPictureCarriesNoPlate() = everyCard(listOf(tv)) { kind, focused ->
        missing(still)
        ShowBackgrounds.learn(show.id, background)
        val shown = art(kind, episode(logo = logo), focused)
        assertTrue(shown.logoPixels() > SEEN, "the logo is over the picture")
        assertTrue(shown.count(BackgroundInk) > shown.pixels.size / 2, "the picture fills the card")
    }

    @Test fun theYearStandsWithTheTitleOnTheTvPlate() = everyCard(listOf(tv)) { kind, focused ->
        missing(still, poster)
        val one = art(kind, episode(year = 2031), focused)
        val other = art(kind, episode(year = 2028), focused)
        assertFalse(one.pixels.contentEquals(other.pixels), "the year is on the plate")
    }

    @Test fun aLateLogoTakesTheTitlesPlaceInOneFrame() = everyCard(focus = listOf(false)) { kind, _ ->
        missing(still, poster)
        hold(logo)
        scene(kind, episode(logo = logo), focused = false) { next ->
            repeat(SETTLE) { next() }
            assertTrue(next().titlePixels() > 0, "the title stands in while the logo loads")
            release(logo)
            val arriving = List(SETTLE) { next() }
            assertTrue(arriving.last().logoPixels() > SEEN, "the logo arrives")
            assertTrue(arriving.none { it.logoPixels() > 0 && it.titlePixels() > 0 }, "the logo and the title share a frame")
            assertTrue(arriving.none { it.logoPixels() == 0 && it.titlePixels() == 0 }, "the plate is empty for a frame")
        }
    }

    @Test fun theLogoStandsInTheSamePlaceOnThePlateAndOverAPicture() = everyCard(listOf(tv)) { kind, focused ->
        val pictured = art(kind, episode(logo = logo), focused).logoBox()
        missing(url("other"), poster)
        val plated = art(kind, episode(still = url("other"), logo = logo), focused).logoBox()
        assertTrue(pictured.zip(plated).all { (a, b) -> abs(a - b) <= 1 }, "over a picture: $pictured, on the plate: $plated")
    }

    @Test fun aLogoHiddenOverPicturesStillNamesThePlate() = everyCard(listOf(Kind("TV, hidden logo", true, 384) { card, modifier ->
        TvCatalogCard(card, 1f, false, modifier, focused = {}, open = {}, logoAlpha = { 0f })
    })) { kind, focused ->
        assertEquals(0, art(kind, episode(logo = logo), focused).logoPixels(), "the logo stays hidden over a picture")
        missing(url("other"), poster)
        assertTrue(art(kind, episode(still = url("other"), logo = logo), focused).logoPixels() > SEEN, "the plate has a name")
    }

    @Test fun focusReachesTheCard() = everyCard(focus = listOf(true)) { kind, _ ->
        missing(still, poster)
        assertFalse(art(kind, episode(), focused = true).pixels.contentEquals(art(kind, episode(), focused = false).pixels), "the focused card looks focused")
    }

    private fun everyCard(kinds: List<Kind> = this.kinds, focus: List<Boolean> = listOf(false, true), check: FakeCardArt.(Kind, Boolean) -> Unit) {
        val failures = kinds.flatMap { kind -> focus.map { kind to it } }.mapNotNull { (kind, focused) ->
            val art = FakeCardArt()
            runCatching { art.served { art.check(kind, focused) } }.exceptionOrNull()
                ?.let { "${kind.name}, ${if (focused) "focused" else "unfocused"}: ${it.message?.take(300) ?: it}" }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun art(kind: Kind, card: Card, focused: Boolean): Look = scene(kind, card, focused) { next ->
        repeat(SETTLE) { next() }
        next()
    }

    private fun <T> scene(kind: Kind, card: Card, focused: Boolean, block: (() -> Look) -> T): T {
        val height = kind.width * 9 / 16
        val scene: ImageComposeScene = uiScene(kind.width + 2 * MARGIN, height + 160) {
            ViptvTheme(kind.television) {
                Box(Modifier.fillMaxSize().background(Palette.background).padding(MARGIN.dp)) {
                    val requester = remember { FocusRequester() }
                    kind.draw(card, Modifier.focusRequester(requester))
                    if (focused) LaunchedEffect(Unit) { requester.requestFocus() }
                }
            }
        }
        var frame = 0L
        try {
            return block { scene.look(frame++ * FRAME_NANOS).crop(MARGIN, MARGIN, kind.width, height) }
        } finally {
            scene.close()
        }
    }

    private fun Int.isLogo() = (this shr 16 and 0xFF) > 200 && (this and 0xFF) > 200 && (this shr 8 and 0xFF) < 60

    private fun Look.logoPixels() = pixels.count { it.isLogo() }

    private fun Look.titlePixels() = pixels.count { pixel ->
        val channels = listOf(pixel shr 16 and 0xFF, pixel shr 8 and 0xFF, pixel and 0xFF)
        channels.min() >= 110 && channels.max() - channels.min() <= 16
    }

    private fun Look.logoBox(): List<Int> {
        val found = pixels.indices.filter { pixels[it].isLogo() }
        assertTrue(found.isNotEmpty(), "the logo is drawn")
        return listOf(found.minOf { it % width }, found.minOf { it / width }, found.maxOf { it % width }, found.maxOf { it / width })
    }

    private companion object {
        const val MARGIN = 32
        const val SEEN = 800
        const val SETTLE = 40
    }
}
