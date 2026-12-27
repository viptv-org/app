package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.player.PlaybackTrackRow
import org.viptv.app.features.player.TvTrackRow
import org.viptv.app.theme.ViptvTheme
import kotlin.math.abs
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@RunWith(CaseRunner::class)
class TrackRowPaddingUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    class Kind(val name: String, val width: Int, val oneLine: Float, val twoLines: Float, val row: @Composable (String, String?, String?) -> Unit) {
        override fun toString() = name
    }
    private class Row(val above: Float, val below: Float, val height: Float)

    private val kinds = listOf(
        Kind("phone", 390, 60f, 60f) { title, detail, reason -> PlaybackTrackRow(title, detail, false, error = reason, retry = {}, minimumHeight = 60.dp) {} },
        Kind("desktop", 420, 64f, 64f) { title, detail, reason -> PlaybackTrackRow(title, detail, false, error = reason, retry = {}, minimumHeight = 64.dp) {} },
        Kind("desktop without Retry", 420, 64f, 64f) { title, detail, reason -> PlaybackTrackRow(title, detail, false, error = reason, minimumHeight = 64.dp) {} },
        Kind("tv", 560, 80f, 80f) { title, detail, reason -> TvTrackRow(title, false, 1f, null, error = reason, secondary = detail) {} },
        Kind("tv settings", 560, 64f, 66f) { title, detail, reason -> TvTrackRow(title, false, 1f, null, error = reason, secondary = detail, compact = true) {} },
    )

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun measure(kind: Kind, textScale: Float, detail: String?, reason: String?): Row {
        val scene = uiScene(kind.width, 600, Density(1f, textScale)) { ViptvTheme { Column(Modifier.width(kind.width.dp)) { kind.row("Spanish", detail, reason) } } }
        try {
            repeat(4) { scene.renderFrame(it * 16_666_667L) }
            val nodes = scene.semanticsOwners.flatMap { it.unmergedRootSemanticsNode.all() }
            val row = nodes.first { it.config.contains(SemanticsActions.OnClick) }.boundsInRoot
            val lines = listOfNotNull("Spanish", detail, reason).map { text ->
                nodes.first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }.boundsInRoot
            }
            return Row(lines.first().top - row.top, row.bottom - lines.last().bottom, row.height)
        } finally { scene.close() }
    }

    @Test @Each("kinds") fun aRowThatGrowsKeepsThePaddingOfATwoLineRow(kind: Kind) {
        for (textScale in listOf(1f, 1.3f)) {
            val normal = measure(kind, textScale, "Stereo", null)
            if (textScale == 1f) assertEquals(kind.twoLines, normal.height, "a two-line row changed its height")
            for (reason in listOf("Not saved.", "Could not save this track choice to the profile. Check your connection and try again in a moment.")) {
                val grown = measure(kind, textScale, "Stereo", reason)
                assertTrue(grown.height > normal.height, "the row did not grow")
                assertTrue(abs(grown.above - normal.above) <= 1f, "$textScale: ${grown.above} above the first line, ${normal.above} in a two-line row")
                assertTrue(abs(grown.below - normal.below) <= 1f, "$textScale: ${grown.below} below the last line, ${normal.below} in a two-line row")
            }
        }
    }

    @Test @Each("kinds") fun aRowWithOneLineKeepsItsHeight(kind: Kind) {
        for (textScale in listOf(1f, 1.3f)) assertEquals(kind.oneLine, measure(kind, textScale, null, null).height, "$textScale")
    }
}
