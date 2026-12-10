@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.state.Screen

class PageMatrixTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun everyScreenIsInThePageCatalogOnEveryFormFactor() {
        val missing = Screen.entries.flatMap { screen -> FormFactor.entries.map { screen to it } }
            .filter { cell -> cell !in PageCatalog.unrendered && PageCatalog.pages.none { it.screen == cell.first && cell.second in it.formFactors } }
        assertTrue(missing.isEmpty(), "add a CatalogPage for ${missing.joinToString { "${it.first} on ${it.second}" }} to PageCatalog")
    }

    @Test fun noPageCutsOrClipsItsTextOnAnySurface() = assertNone(Invariant.TextFits, "cut or clipped texts")

    @Test fun noPageRunsTextPastTheScreenOnAnySurface() = assertNone(Invariant.OnScreen, "texts past the screen edge")

    private fun assertNone(invariant: Invariant, what: String) {
        val failures = renders().flatMap { render -> render.problems[invariant].orEmpty().map { "${render.surface} / ${render.page}: $it" } }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", prefix = "${failures.size} $what:\n"))
    }

    private enum class Invariant { TextFits, OnScreen }

    private class Render(val surface: TestSurface, val page: CatalogPage, val problems: Map<Invariant, List<String>>)

    private fun renders(): List<Render> = cache ?: Surfaces.selected().flatMap { surface ->
        PageCatalog.on(surface).map { page -> render(surface, page) }
    }.also { cache = it }

    private fun render(surface: TestSurface, page: CatalogPage): Render {
        val scene = surface.scene { page.content(surface) }
        try {
            settle(scene)
            scene.capture("VIPTV_PAGES_CAPTURE_DIR", surface, page.name, SETTLE_FRAMES * FRAME_NANOS)
            val screen = Rect(0f, 0f, surface.width.toFloat(), surface.height.toFloat())
            val problems = textNodes(scene).mapNotNull { (text, ancestors) -> problem(surface, screen, text, ancestors) }.distinct()
            return Render(surface, page, problems.groupBy({ it.first }, { it.second }))
        } finally { scene.close() }
    }

    private fun textNodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode, emptyList()) }

    private fun settle(scene: ImageComposeScene) {
        val settleNanos = SETTLE_FRAMES * FRAME_NANOS
        scene.render(0L).close()
        scene.render(FRAME_NANOS).close()
        scene.render(settleNanos / 2).close()
        var time = settleNanos
        var previous = ""
        repeat(MAX_SETTLE_PASSES) { pass ->
            scene.render(time).close()
            val signature = textNodes(scene).mapNotNull { (node, _) ->
                if (!node.config.contains(SemanticsProperties.Text)) null else "${node.label()}@${node.positionInRoot}:${node.size}"
            }.joinToString("|")
            if (pass > 0 && signature == previous) return
            previous = signature
            time += FRAME_NANOS
        }
    }

    private fun problem(surface: TestSurface, screen: Rect, text: SemanticsNode, ancestors: List<SemanticsNode>): Pair<Invariant, String>? {
        if (!text.config.contains(SemanticsProperties.Text) || !text.config.contains(SemanticsActions.GetTextLayoutResult)) return null
        val label = text.label()
        if (label.isBlank() || text.boundsInRoot.height <= 0f || text.boundsInRoot.width <= 0f) return null
        val drawn = Rect(text.positionInRoot.x, text.positionInRoot.y, text.positionInRoot.x + text.size.width, text.positionInRoot.y + text.size.height)
        if (!screen.overlaps(drawn)) return null
        if (ancestors.any { it.scrolls() && !it.boundsInRoot.containsRect(drawn) }) return null
        val layout = text.layout() ?: return null
        val name = "\"${label.replace('\n', ' ').take(48)}\""
        return when {
            !screen.containsRect(drawn) -> Invariant.OnScreen to "$name runs past the screen edge ($drawn)"
            layout.size.height < layout.multiParagraph.height - 1f ->
                Invariant.TextFits to "$name is cut vertically (${layout.size.height} of ${layout.multiParagraph.height} px)"
            text.boundsInRoot.height < text.size.height - 1f ->
                Invariant.TextFits to "$name is clipped by its container (${text.boundsInRoot.height} of ${text.size.height} px shown)"
            (0 until layout.lineCount).any { layout.lineWidth(it) > layout.size.width + 1f } ->
                Invariant.TextFits to "$name overflows its width (${(0 until layout.lineCount).maxOf { layout.lineWidth(it) }} of ${layout.size.width} px)"
            surface.television && layout.lineSpacing() > MAX_LINE_SPACING ->
                Invariant.TextFits to "$name sits in a line ${"%.1f".format(layout.lineSpacing())}x its font size"
            else -> null
        }
    }

    private fun TextLayoutResult.lineWidth(line: Int) = getLineRight(line) - getLineLeft(line)

    private fun TextLayoutResult.lineSpacing(): Float {
        val fontPx = with(layoutInput.density) { layoutInput.style.fontSize.toPx() }
        return multiParagraph.height / lineCount / fontPx
    }

    private fun flatten(node: SemanticsNode, ancestors: List<SemanticsNode>): List<Pair<SemanticsNode, List<SemanticsNode>>> =
        listOf(node to ancestors) + node.children.flatMap { flatten(it, ancestors + node) }

    private fun SemanticsNode.scrolls() = config.contains(SemanticsProperties.VerticalScrollAxisRange) ||
        config.contains(SemanticsProperties.HorizontalScrollAxisRange)

    private fun Rect.containsRect(other: Rect) =
        other.left >= left - 0.5f && other.top >= top - 0.5f && other.right <= right + 0.5f && other.bottom <= bottom + 0.5f

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.singleOrNull()
    }

    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private companion object {
        const val FRAME_NANOS = 16_666_667L
        const val SETTLE_FRAMES = 90
        const val MAX_SETTLE_PASSES = 12
        const val MAX_LINE_SPACING = 1.7f
        var cache: List<Render>? = null
    }
}
