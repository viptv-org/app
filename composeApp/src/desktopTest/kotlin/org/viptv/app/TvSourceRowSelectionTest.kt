@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.*

class TvSourceRowSelectionTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aFocusedRowIsNotCheckedAndOnlyTheSelectedSourceCarriesTheCheck() {
        val first = source("first", "Torrentio")
        val second = source("second", "Comet")
        val focus = FocusRequester()
        val scene = ImageComposeScene(960, 400, Density(1f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                LaunchedEffect(Unit) { focus.requestFocus() }
                Column(Modifier.padding(32.dp)) {
                    TvSourceRow(first, TvSourceInfo("1080p"), 1f, null, true, {}, selected = true)
                    Spacer(Modifier.height(16.dp))
                    TvSourceRow(second, TvSourceInfo("1080p"), 1f, focus, true, {}, selected = false)
                }
            } }
        }
        try {
            repeat(8) { scene.render(it * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            val rows = nodes.filter { it.config.contains(SemanticsActions.OnClick) }.sortedBy { it.boundsInRoot.top }
            assertEquals(2, rows.size, "two source rows")
            val check = nodes.single { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Selected source") }
            assertTrue(check.boundsInRoot.center in rows[0].boundsInRoot, "the check stays on the selected row")
            assertFalse(check.boundsInRoot.center in rows[1].boundsInRoot)
            val focused = nodes.first { it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertTrue(focused.boundsInRoot.center in rows[1].boundsInRoot, "focus is on the unselected row")
            assertFalse(rows[1].containsCheck(nodes))
        } finally { scene.close() }
    }

    @Test fun anUnselectedFocusedRowHasNoCheckMark() {
        val source = source("only", "Torrentio")
        val focus = FocusRequester()
        val scene = ImageComposeScene(960, 300, Density(1f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                LaunchedEffect(Unit) { focus.requestFocus() }
                TvSourceRow(source, TvSourceInfo("1080p"), 1f, focus, true, {}, selected = false)
            } }
        }
        try {
            repeat(8) { scene.render(it * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Focused) == true }, "the row is focused")
            assertTrue(nodes.none { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Selected source") },
                "a focused row does not show the selected check")
        } finally { scene.close() }
    }

    private fun SemanticsNode.containsCheck(nodes: List<SemanticsNode>): Boolean = nodes.any { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Selected source") &&
            node.boundsInRoot.center in boundsInRoot
    }

    private fun Rect.contains(point: androidx.compose.ui.geometry.Offset): Boolean =
        point.x in left..right && point.y in top..bottom

    private fun source(id: String, provider: String) = SourceCandidate(id, "addon:$id", "$provider\n1080p",
        detail = "$provider release $id", quality_height = 1080,
        presentation = SourcePresentation(provider_name = provider))
}
