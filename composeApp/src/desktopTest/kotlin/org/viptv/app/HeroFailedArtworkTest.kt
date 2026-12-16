package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.features.home.HeroArtworkWaitMillis
import org.viptv.app.features.home.HeroCarousel
import org.viptv.app.features.home.PhoneHero
import org.viptv.app.features.home.rememberHeroCarousel
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(90)
class HeroFailedArtworkTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun card(id: String) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture", title = "Card $id",
        badges = emptyList(), landscape = "https://images.example/$id.jpg")

    private val cards = listOf(card("a"), card("b"), card("c"))

    private fun pumpUntil(content: @Composable (MutableState<HeroCarousel?>) -> Unit, millis: Long, done: (HeroCarousel) -> Boolean): HeroCarousel {
        val observed = mutableStateOf<HeroCarousel?>(null)
        val start = System.nanoTime()
        val scene = ImageComposeScene(390, 844, Density(1f)) { ViptvTheme { content(observed) } }
        try {
            val until = System.nanoTime() + millis * 1_000_000
            scene.render(0).close()
            while (System.nanoTime() < until) {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                if (scene.hasInvalidations()) scene.render(System.nanoTime() - start).close()
                observed.value?.takeIf(done)?.let { return it }
                Thread.sleep(4)
            }
            return assertNotNull(observed.value)
        } finally {
            scene.close()
        }
    }

    @Test fun carouselAdvancesPastSlidesWhoseArtworkFails() {
        val shown = pumpUntil({ observed ->
            val carousel = rememberHeroCarousel(cards, enabled = true, scopeKey = Unit)
            SideEffect { observed.value = carousel }
            carousel.card?.let { PhoneHero(it, {}, {}, false, carousel) }
        }, millis = 12_000) { it.index >= 1 }
        assertEquals(1, shown.index, "a failed slide counts as ready, so its eight seconds run and the hero moves on")
    }

    @Test fun carouselAdvancesWhenArtworkNeverReports() {
        val shown = pumpUntil({ observed ->
            val carousel = rememberHeroCarousel(cards, enabled = true, scopeKey = Unit)
            SideEffect { observed.value = carousel }
        }, millis = HeroArtworkWaitMillis + 12_000) { it.index >= 1 }
        assertEquals(1, shown.index, "a slide whose artwork never loads or fails starts its interval after the wait")
    }
}
