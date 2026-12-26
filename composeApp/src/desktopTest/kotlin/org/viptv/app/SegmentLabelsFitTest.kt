@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.SegmentedControl
import org.viptv.app.features.library.MyListSegmentLabels
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@TestTimeout(120)
@RunWith(CaseRunner::class)
internal class SegmentLabelsFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    internal class Fit(val labels: List<String>, val width: Int, val fontScale: Float) {
        override fun toString() = "${labels.size} tabs in ${width}dp @${fontScale}x"
    }

    private val organizer = listOf("Categories", "Rebuild Lineup", "Health & EPG")
    private val fits = listOf(organizer, MyListSegmentLabels).flatMap { labels ->
        listOf(320, 360, 390, 430, 600, 800, 1280).flatMap { width -> listOf(1f, 1.15f, 1.3f, 2f).map { Fit(labels, width, it) } }
    }
    private val phones = listOf(1f, 1.3f, 2f).map { TestSurface("phone-360 @${it}x", 360, 2400, 1f, FormFactor.Touch, fontScale = it) }

    private fun TextLayoutResult.cut() = multiParagraph.didExceedMaxLines || (0 until lineCount).any {
        getLineBottom(it) > size.height + 1 || getLineRight(it) - getLineLeft(it) > size.width + 1 }

    private fun below(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::below)

    private fun words(text: SemanticsNode) = text.config[SemanticsProperties.Text].single().text

    private fun problems(nodes: List<SemanticsNode>, labels: List<String>, width: Int): List<String> {
        val (tabs, texts) = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }
            .map { tab -> tab to below(tab).single { it.config.contains(SemanticsProperties.Text) } }
            .filter { (_, text) -> words(text) in labels }.unzip()
        assertEquals(labels, texts.map(::words))
        return tabs.zip(texts).flatMap { (tab, text) ->
            val layout = mutableListOf<TextLayoutResult>().also { text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
            val label = layout.layoutInput.text.text
            val lines = (0 until layout.lineCount).map { label.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
            val drawn = text.boundsInRoot
            listOfNotNull(
                "$label is cut off".takeIf { layout.cut() || drawn.width < layout.size.width - 1 || drawn.height < layout.size.height - 1 },
                "$label breaks inside a word: $lines".takeIf { lines.joinToString(" ") != label },
                "$label leaves the screen: ${tab.boundsInRoot}".takeIf { tab.boundsInRoot.left < 0 || tab.boundsInRoot.right > width },
                "$label is ${tab.size.height} high".takeIf { tab.size.height < 40 },
            )
        } + texts.zipWithNext().filter { (a, b) -> a.boundsInRoot.overlaps(b.boundsInRoot) }.map { "two labels overlap at ${it.first.boundsInRoot}" }
    }

    @Test @Each("fits") fun everyLabelIsWhole(fit: Fit) {
        val scene = uiScene(fit.width, 400, Density(1f, fit.fontScale)) {
            ViptvTheme { Box(Modifier.fillMaxWidth().padding(16.dp)) { SegmentedControl(fit.labels, 0, {}) } }
        }
        try {
            repeat(4) { scene.renderFrame(it * FRAME_NANOS) }
            assertEquals(emptyList(), problems(scene.everyNode(), fit.labels, fit.width))
        } finally { scene.close() }
    }

    @Test @Each("phones") fun theOrganizerTabsAreWholeOnANarrowPhone(surface: TestSurface) {
        val server = SettingsReadsServer().apply { answers += organizerAnswers }
        SettingsReadsPage(surface, deterministicImages, "Source integrations", server).use { page -> with(page) {
            openOrganizer("Categories")
            frames(20)
            capture("organizer-tabs")
            assertEquals(emptyList(), problems(everyNode(), organizer, surface.width))
            for (tab in organizer) {
                activate(tab)
                val selected = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && it.config.getOrNull(SemanticsProperties.Selected) == true }.map(::label)
                assertEquals(listOf(tab), selected.filter { it in organizer }, "$surface: a press on $tab")
            }
        } }
    }
}
