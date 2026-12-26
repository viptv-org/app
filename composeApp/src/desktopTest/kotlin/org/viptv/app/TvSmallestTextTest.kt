package org.viptv.app

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.TvPageScene.Companion.isShown
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.TvPageScene.Companion.laidOut
import org.viptv.app.TvPageScene.Companion.smallestText
import org.viptv.app.features.entry.loadAvatarCatalog
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(600)
class TvSmallestTextTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val pages get() = (TvPages.catalog + TvPages.setup).filter { it.name.startsWith("settings") }

    @Test fun noTextOnASettingsPageIsSmallerThanTheSmallestTvText() {
        runBlocking { loadAvatarCatalog() }
        val problems = pages.flatMap { page ->
            SCREENS.flatMap { surface ->
                TvPageScene(deterministicImages, surface, page).use { scene ->
                    val sizes = scene.nodes().filter { it.isShown() }.mapNotNull { node -> node.smallestText()?.let { node.label() to it * DESIGN_WIDTH / surface.width } }
                    assertTrue(sizes.isNotEmpty(), "${page.name} on $surface shows no text")
                    sizes.filter { (_, size) -> size < SMALLEST - ROUNDING }
                        .map { (text, size) -> "${page.name} on $surface draws '$text' at ${(size * 10).roundToInt() / 10f}" }
                }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} texts are smaller than $SMALLEST:\n${problems.joinToString("\n")}")
    }

    @Test fun aLongTitleTakesASecondLineAndIsNeverCutShort() {
        val page = TvPages.setup.single { it.name == "settings-titles-long" }
        for (surface in TvTextAndRingRoomTest.TEXT_SIZES.take(2)) TvPageScene(deterministicImages, surface, page).use { scene ->
            val titles = scene.nodes().filter { it.isShown() && it.label() == TvStatePages.LONG_TITLE }.mapNotNull { it.laidOut() }
            assertTrue(titles.isNotEmpty(), "$surface shows no long title")
            titles.forEach { title ->
                assertEquals(2, title.lineCount, "$surface: the lines of the long title")
                assertEquals(TvStatePages.LONG_TITLE.length, title.getLineEnd(title.lineCount - 1, visibleEnd = true), "$surface: where the long title ends")
            }
        }
    }

    private companion object {
        const val DESIGN_WIDTH = 1920f
        const val SMALLEST = 18f
        const val ROUNDING = .1f
        val SCREENS = listOf(TestSurface("tv-1920", 1920, 1080, 1f, FormFactor.Television), Surfaces.tv)
    }
}
