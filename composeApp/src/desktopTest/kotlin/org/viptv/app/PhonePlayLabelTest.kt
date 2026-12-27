@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class PhonePlayLabelTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun linesOfThePlayLabel(surface: TestSurface): List<String> {
        val page = PageCatalog.pages.first { it.name == "title-series" }
        val scene = surface.scene(deterministicImages) { page.content(surface) }
        try {
            repeat(12) { scene.renderFrame(it * 16_000_000L) }
            fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
            val label = scene.semanticsOwners.flatMap { all(it.unmergedRootSemanticsNode) }
                .single { it.config.getOrNull(SemanticsProperties.Text).orEmpty().singleOrNull()?.text == "Resume S1 E2" }
            val layout = mutableListOf<TextLayoutResult>().also { label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
            val drawn = layout.layoutInput.text.text
            return (0 until layout.lineCount).map { drawn.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim().replace('\u00A0', ' ') }
        } finally { scene.close() }
    }

    @Test fun aLabelOnTwoLinesKeepsTheEpisodeTogether() =
        assertEquals(listOf("Resume", "S1 E2"), linesOfThePlayLabel(Surfaces.phoneLargeFont2))

    @Test fun aLabelThatFitsStaysOnOneLine() =
        assertEquals(listOf("Resume S1 E2"), linesOfThePlayLabel(Surfaces.phone))
}
