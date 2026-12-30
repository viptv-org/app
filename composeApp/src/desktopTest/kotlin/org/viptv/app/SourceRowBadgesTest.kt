@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.FakeDownloads.Companion.GIB
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.FakeDownloads.Companion.item
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.flatten
import org.viptv.app.TvPageScene.Companion.isText
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.TvPageScene.Companion.laidOut
import org.viptv.app.connection.SourceGroups
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.features.sources.DIDNT_START_LABEL
import org.viptv.app.features.sources.DOWNLOADED_BADGE
import org.viptv.app.features.sources.PLAYING_MARKER
import org.viptv.app.features.sources.SourceRow
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.features.sources.qualityLabel
import org.viptv.app.features.sources.savedLine
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation

@RunWith(CaseRunner::class)
internal class SourceRowBadgesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    internal class Picker(val surface: TestSurface, val size: String, val name: String) {
        override fun toString() = "$surface, $size name"
    }

    private val surfaces = listOf(1f, 1.15f, 1.3f, 1.5f, 2f).map { TestSurface("tv-text-$it", 960, 540, 2f, FormFactor.Television, tvTextScale = it) } +
        listOf(Surfaces.phone, Surfaces.phoneLargeFont, Surfaces.tablet, Surfaces.desktop1280, Surfaces.desktop1440, Surfaces.web, Surfaces.webPhone)
    private val pickers = surfaces.flatMap { surface -> NAMES.map { (size, name) -> Picker(surface, size, name) } }

    @Test @Each("pickers") fun aRowWithEveryBadgeShowsItsNameAndCutsNoBadge(picker: Picker) {
        val shown = if (picker.surface.television) LABELS else LABELS - CACHE
        TvPageScene(deterministicImages, picker.surface, page(picker)).use { scene ->
            fun row(text: String) = scene.controls().last { row -> flatten(row).any { it.isText() && it.label() == text } }
            fun texts() = flatten(row(SAVED)).filter { it.isText() && it.layoutInfo.isPlaced }
            if (picker.surface.television) assertTrue(scene.focus(row(OTHER)), "$picker: the other row takes the remote")

            val still = texts()
            val details = still.single { it.label() == DETAIL }.box()
            val name = still.single { it.label() == picker.name }
            val whole = ceil(checkNotNull(name.laidOut()).multiParagraph.maxIntrinsicWidth)
            assertTrue(name.size.width >= minOf(whole, details.width) - ROUNDING, "$picker: the name has ${name.size.width} of $whole px on a line of ${details.width}")

            val labels = still.filter { it.label() in shown }
            val cut = labels.filterNot { label ->
                checkNotNull(label.laidOut()).getLineRight(0) <= label.size.width + ROUNDING &&
                    label.box().left >= details.left - ROUNDING && label.box().right <= details.right + ROUNDING
            }
            assertEquals(emptyList(), cut.map { it.label() }, "$picker: cut labels")
            assertEquals(emptyList(), (if (picker.surface.tvTextScale <= LARGEST_OFFERED) listOf(BEST_MATCH_MARKER, DOWNLOADED_BADGE) else listOf(BEST_MATCH_MARKER)) - labels.map { it.label() }.toSet(), "$picker: badges out of sight")
            val tagLine = labels.filter { it.box().top > details.top }.sortedBy { it.box().left }.map { it.label() }
            assertEquals(shown.filter { it in tagLine }, tagLine, "$picker: the order on the tag line")

            assertTrue(scene.focus(row(SAVED)), "$picker: the row takes the focus")
            scene.settle()
            assertEquals(shown.toSet(), texts().map { it.label() }.filter { it in shown }.toSet(), "$picker: labels of the focused row")
        }
    }

    @Test @Each("surfaces") fun badgesNeverChangeTheHeightOfARow(surface: TestSurface) {
        val scale = surface.widthDp / 1920f
        val width = if (surface.television) 660.dp * scale else if (surface.compact) 366.dp else 437.dp
        val rows = NAMES.values.flatMap { name -> listOf(true, false).map { source(name) to it } }
        val page = TvPage("source-rows") {
            surface.Themed {
                Box {
                    Column(Modifier.width(width).verticalScroll(rememberScrollState())) {
                        rows.forEach { (source, marked) ->
                            if (surface.television) TvSourceRow(source, TvSourceInfo(source.qualityLabel()), scale, null, true, {}, bestMatch = marked, didntStart = marked)
                            else SourceRow(source, false, {}, bestMatch = marked, didntStart = marked)
                        }
                    }
                }
            }
        }
        TvPageScene(deterministicImages, surface, page).use { scene ->
            val heights = scene.nodes().filter { it.config.contains(SemanticsActions.OnClick) }.map { it.size.height }
            assertEquals(rows.size, heights.size, "$surface: one row for each source")
            assertEquals(1, heights.distinct().size, "$surface: $heights")
        }
    }

    private fun page(picker: Picker): TvPage {
        val sources = listOf(source(picker.name).copy(id = CROWDED), source(OTHER).copy(id = "other"))
        val surface = picker.surface
        return TvPage("picker") {
            surface.Themed {
                SourcesScreen(film, sources, busy = false, error = null, choose = {}, back = {}, television = surface.television,
                    tablet = surface.formFactor == FormFactor.Touch && !surface.compact, groups = SourceGroups(listOf(CROWDED), CROWDED), failed = listOf(CROWDED),
                    playingSource = CROWDED, downloadedSources = mapOf(CROWDED to item(film, DownloadState.Completed, total = SIZE)))
            }
        }
    }

    private companion object {
        const val ROUNDING = 1f
        const val LARGEST_OFFERED = 1.3f
        const val CROWDED = "crowded"
        const val OTHER = "Orchard"
        const val DETAIL = "The Glass Harbour 2026 2160p"
        const val CACHE = "Not cached · Real-Debrid"
        const val SIZE = 57L * GIB
        val SAVED = savedLine(SIZE)
        val NAMES = mapOf("short" to "Lantern", "medium" to "Harbour Lights Beta", "long" to "The Harbour Lights Community Collection of Restored Films")
        val LABELS = listOf(BEST_MATCH_MARKER, DOWNLOADED_BADGE, DIDNT_START_LABEL, PLAYING_MARKER, CACHE, "Dubbed", "Multi audio", "HDR", "Dolby Vision", "Remux", "57 GB")
        val film = episode(1, 3)

        fun source(name: String) = SourceCandidate(name, "addon:$name", "[RD⏳] $name", detail = DETAIL, quality_height = 2160,
            audio_flags = listOf("dubbed", "dual"), dynamic_range = listOf("dv", "hdr"), release_type = "remux", delivery = "direct",
            presentation = SourcePresentation(provider_name = name, size_bytes = SIZE))
    }
}
