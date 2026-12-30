@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.flatten
import org.viptv.app.TvPageScene.Companion.isText
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.TvPageScene.Companion.laidOut
import org.viptv.app.TvPageScene.Companion.scrollingLine
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.features.sources.qualityLabel
import org.viptv.app.features.sources.rowSizeLabel
import org.viptv.app.features.sources.sourceTags
import org.viptv.engine.wire.SourceCandidate

@RunWith(CaseRunner::class)
internal class TvSourceLabelsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val offered = listOf(1f, 1.15f, 1.3f).map(::tv)
    private val checked = offered + listOf(1.5f, 2f).map(::tv)

    @Test @Each("checked") fun theRowWithTheRemoteScrollsLabelsThatDoNotFit(surface: TestSurface) {
        val page = TvPages.browsing.single { it.name == TvStatePages.SOURCE_LABELS }
        val source = TvStatePages.labelledSources.maxBy { it.sourceTags().size }
        val labels = source.sourceTags() + listOfNotNull(source.rowSizeLabel())
        TvPageScene(deterministicImages, surface, page).use { scene ->
            fun row() = scene.controls().first { row -> flatten(row).any { it.label() == labels.first() } }
            assertTrue(scene.focus(row()), "the row takes the remote")
            scene.settle()
            val line = flatten(row()).filter { it.isText() && it.layoutInfo.isPlaced && it.label() in labels }
            assertEquals(labels, line.map { it.label() }, "$surface: the labels on the line")
            val window = checkNotNull(line.first().scrollingLine()).box()
            val drawn = List(LOOKS) { scene.settle(); scene.across(window) }
            assertEquals(LOOKS, drawn.distinct().size, "$surface: different parts of the line over time")
        }
    }

    @Test @Each("checked") fun everyRowHasTheSameHeight(surface: TestSurface) = list(surface, TvStatePages.labelledSources) { rows ->
        assertEquals(1, rows.map { it.size.height }.distinct().size, "$surface: ${rows.map { it.size.height }}")
    }

    @Test @Each("offered") fun noLabelBesideTheNameIsCut(surface: TestSurface) {
        val names = SERVICES.flatMap { listOf("[$it+] $NAME", "[$it download] $NAME") }
        list(surface, names.map { TvStatePages.labelledSources.last().copy(id = it, label = it) }) { rows ->
            assertEquals(names.size, rows.count { row -> flatten(row).any { it.label() == BEST_MATCH_MARKER } }, "$surface: rows with the best match label")
            val cut = rows.flatMap(::flatten).filter { it.isText() && it.label() != NAME }.filter { text ->
                text.laidOut()?.let { laid -> (0 until laid.lineCount).any { laid.getLineRight(it) > laid.size.width + ROUNDING } } == true
            }
            assertEquals(emptyList(), cut.map { it.label() }, "$surface: labels wider than their room")
        }
    }

    private fun list(surface: TestSurface, sources: List<SourceCandidate>, check: (List<SemanticsNode>) -> Unit) {
        val scale = surface.widthDp / DESIGN_WIDTH
        val page = TvPage("source-rows") {
            surface.Themed {
                Box {
                    Column(Modifier.width(LIST_WIDTH.dp * scale).verticalScroll(rememberScrollState())) {
                        sources.forEach { TvSourceRow(it, TvSourceInfo(it.qualityLabel()), scale, null, true, {}, bestMatch = true) }
                    }
                }
            }
        }
        TvPageScene(deterministicImages, surface, page).use { scene ->
            val rows = scene.nodes().filter { it.config.contains(SemanticsActions.OnClick) }
            assertEquals(sources.size, rows.size, "$surface: one row for each source")
            assertEquals(setOf((LIST_WIDTH * surface.width / DESIGN_WIDTH).roundToInt()), rows.map { it.size.width }.toSet(), "$surface: rows as wide as the list")
            check(rows)
        }
    }

    private fun TvPageScene.across(window: Rect): List<Int> = pixels().use { drawn ->
        (window.left.roundToInt() until window.right.roundToInt()).map { drawn.getColor(it, window.center.y.roundToInt()) }
    }

    private companion object {
        const val DESIGN_WIDTH = 1920f
        const val LIST_WIDTH = 660
        const val ROUNDING = 1f
        const val LOOKS = 3
        const val NAME = "Lantern"
        val SERVICES = listOf("TB", "RD", "AD", "PM", "DL")

        fun tv(textSize: Float) = TestSurface("tv-text-$textSize", 960, 540, 2f, FormFactor.Television, tvTextScale = textSize)
    }
}
