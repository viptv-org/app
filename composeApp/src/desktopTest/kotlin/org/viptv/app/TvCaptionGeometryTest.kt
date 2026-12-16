package org.viptv.app

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.features.details.RELATED_HEADING
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(300)
class TvCaptionGeometryTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val scales = listOf(1f, 1.3f, 2f)
    private fun surface(scale: Float) = TestSurface("tv", 960, 540, 2f, FormFactor.Television, fontScale = scale)
    private fun page(name: String) = TvCardPages.all.single { it.name == name }

    @Test fun homeCaptionsEndAtTheOverscanLineUnderTheSummary() = runBlocking {
        val failures = mutableListOf<String>()
        val focused = TvCardFixtures.posters()[0].title
        for (scale in scales) {
            val home = TvCardScenes.render(deterministicImages, surface(scale), page("home-shelf"), blank = false,
                settle = { scene -> TvCardScenes.texts(scene).containsKey(focused) })
            val shelf = home.cards.filter { it.portrait && it.visible.height > 0f }
            if (shelf.isEmpty()) failures += "@${scale}x: no shelf card on screen"
            shelf.filter { it.position.bottom > 1026.5f }.forEach { failures += "@${scale}x: '${it.description.substringBefore(", ")}' caption ends at ${it.position.bottom}, under the 1026 overscan line" }
            val heading = home.texts["New this week"] ?: run { failures += "@${scale}x: no shelf heading"; null }
            val synopsis = home.texts[TvCardFixtures.SYNOPSIS]
            if (heading != null && synopsis != null && heading.top < synopsis.bottom - 0.5f)
                failures += "@${scale}x: shelf heading at ${heading.top} overlaps the synopsis ending at ${synopsis.bottom}"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun browseRowTwoTitlesAreNeverHalfCut() = runBlocking {
        val failures = mutableListOf<String>()
        for (scale in scales) {
            val movies = TvCardScenes.render(deterministicImages, surface(scale), page("movies"), blank = false)
            val rows = movies.cards.groupBy { (it.position.top * 2).toInt() }.toSortedMap().values.toList()
            val second = rows.getOrNull(1) ?: continue
            for (card in second) {
                val top = card.artBottom + 14f
                val bottom = top + 29f * scale
                if (bottom > movies.height + 0.5f && top < movies.height - 0.5f)
                    failures += "@${scale}x: row 2 title spans $top..$bottom across the ${movies.height} screen edge"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun moreLikeThisFitsTheScreenWhenPinned() = runBlocking {
        val failures = mutableListOf<String>()
        for (scale in scales) {
            val details = TvCardScenes.render(deterministicImages, surface(scale), page("details"), blank = false,
                settle = { scene -> TvCardScenes.cards(scene).any { it.focused } })
            val heading = details.texts[RELATED_HEADING]
            if (heading == null || heading.top < -0.5f) failures += "@${scale}x: '$RELATED_HEADING' is off screen at ${heading?.top}"
            val row = details.cards.filter { it.visible.height > 0f }
            if (row.isEmpty()) failures += "@${scale}x: no More Like This card on screen"
            row.filter { it.position.bottom > details.height + 0.5f }.forEach {
                failures += "@${scale}x: '${it.description.substringBefore(", ")}' ends at ${it.position.bottom}, below the screen"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
