package org.viptv.app

import androidx.compose.ui.geometry.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.test.*
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(420)
@RunWith(CaseRunner::class)
class TvCardNamesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val pages = TvCardPages.all.map { it.name }

    private fun band(card: CardBox) = Rect(card.position.left, card.artBottom, card.position.right, card.artBottom + 76f)

    private fun onScreen(band: Rect, card: CardBox, width: Int, height: Int) =
        band.left >= -0.5f && band.top >= -0.5f && band.right <= width + 0.5f && band.bottom <= height + 0.5f &&
            band.left >= card.visible.left - 0.5f && band.right <= card.visible.right + 0.5f &&
            band.top >= card.visible.top - 0.5f && band.bottom <= card.visible.bottom + 0.5f

    private fun differing(a: RenderedPage, b: RenderedPage, band: Rect): Int {
        var count = 0
        for (y in ceil(band.top).toInt() until floor(band.bottom).toInt().coerceAtMost(a.height))
            for (x in ceil(band.left).toInt() until floor(band.right).toInt().coerceAtMost(a.width))
                if (a.bitmap.getColor(x, y) != b.bitmap.getColor(x, y)) count++
        return count
    }

    @Test @Each("pages") fun everyTvCardDrawsItsNameWhetherOrNotItIsFocused(page: String) = drawsNames(page, fontScale = 1f)
    @Test @Each("pages") fun everyTvCardDrawsItsNameAtFontScale2(page: String) = drawsNames(page, fontScale = 2f)

    private fun drawsNames(name: String, fontScale: Float) = runBlocking {
        val surface = TestSurface("tv", 960, 540, 2f, FormFactor.Television, fontScale = fontScale)
        val page = TvCardPages.all.single { it.name == name }
        val named = TvCardScenes.render(deterministicImages, surface, page, blank = false, capture = System.getenv("VIPTV_CARD_NAMES_CAPTURE"))
        val blank = TvCardScenes.render(deterministicImages, surface, page, blank = true)
        fun RenderedPage.places() = cards.map { it.position.round() }.sortedWith(compareBy({ it.top }, { it.left }))
        assertEquals(named.places(), blank.places(), "blank titles moved the cards")
        val failures = mutableListOf<String>()
        val checked = named.cards.filter { onScreen(band(it), it, named.width, named.height) }
        if (checked.isEmpty()) failures += "no card caption is fully on screen"
        for (card in checked) if (differing(named, blank, band(card)) < 20)
            failures += "'${card.description.substringBefore(", ")}' draws no name under its art" + (if (card.focused) " (focused)" else " (unfocused)")
        for (portrait in listOf(true, false)) {
            val kind = named.cards.filter { it.portrait == portrait }
            val wide = (kind.maxOfOrNull { it.position.width } ?: 0f) - (kind.minOfOrNull { it.position.width } ?: 0f)
            val tall = (kind.maxOfOrNull { it.position.height } ?: 0f) - (kind.minOfOrNull { it.position.height } ?: 0f)
            if (wide > 1f || tall > 1f) failures += "focus changed a ${if (portrait) "portrait" else "landscape"} card's bounds: " +
                kind.map { "${it.position.size}${if (it.focused) " focused" else ""}" }.toSet()
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "$name @${fontScale}x\n"))
    }

    private fun Float.roundTo() = (this * 2).toInt() / 2f
    private fun Rect.round() = Rect(left.roundTo(), top.roundTo(), right.roundTo(), bottom.roundTo())

}
