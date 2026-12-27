@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.OverlaysContentKey
import org.viptv.app.components.PopoverMenu
import org.viptv.app.components.PopoverMenuItem
import org.viptv.app.components.TruncationReasonKey
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.pointerClickable
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen

@TestTimeout(600)
@RunWith(CaseRunner::class)
internal class PageMatrixTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun everyScreenIsInThePageCatalogOnEveryFormFactor() {
        val missing = Screen.entries.flatMap { screen -> FormFactor.entries.map { screen to it } }
            .filter { cell -> cell !in PageCatalog.unrendered && PageCatalog.pages.none { it.screen == cell.first && cell.second in it.formFactors } }
        assertTrue(missing.isEmpty(), "add a CatalogPage for ${missing.joinToString { "${it.first} on ${it.second}" }} to PageCatalog")
    }

    class Cell(val surface: TestSurface, val page: CatalogPage) {
        override fun toString() = "$page on $surface"
    }

    private val cells = Surfaces.selected().flatMap { surface -> PageCatalog.on(surface).map { Cell(surface, it) } }

    private data class KnownException(val issue: Int, val kinds: Set<Invariant>)

    private val knownExceptions: Map<Pair<String, String>, KnownException> = mapOf(
        ("home-offline" to "tv-large-text-2") to KnownException(2305, setOf(Invariant.OnScreen)),
        ("home-failure-line" to "phone-large-font-2") to KnownException(2305, setOf(Invariant.TextFits)),
        ("home-failure-line" to "tv-large-text-2") to KnownException(2305, setOf(Invariant.Overlap)),
        ("home-offline-failure" to "phone-large-font-2") to KnownException(2305, setOf(Invariant.TextFits)),
        ("home-offline-failure" to "tv-large-text-2") to KnownException(2305, setOf(Invariant.OnScreen, Invariant.Overlap)),
        ("pin" to "phone-large-font-2") to KnownException(2307, setOf(Invariant.TextFits)),
        ("title-series" to "phone-large-font-2") to KnownException(2308, setOf(Invariant.NoEllipsis)),
        ("title-seasons" to "phone-large-font-2") to KnownException(2308, setOf(Invariant.NoEllipsis)),
        ("live" to "phone-large-font-2") to KnownException(2308, setOf(Invariant.NoEllipsis)),
        ("settings-signout" to "phone-landscape-small-large-font") to KnownException(2309, setOf(Invariant.TextFits)),
        ("player" to "phone-landscape-small-large-font") to KnownException(2310, setOf(Invariant.Overlap)),
    )

    @Test @Each("cells") fun everyPageDrawsItsTextWhole(cell: Cell) {
        val problems = inspect(cell.surface, captureName = cell.page.name, content = cell.page.content)
        verifyProblems(cell, problems)
    }

    private fun report(cell: Cell, problems: Map<Invariant, List<String>>) = problems.entries.joinToString("\n") { (invariant, found) ->
        found.joinToString("\n", prefix = "$cell: ${found.size} ${invariant.broken}:\n")
    }

    private fun verifyProblems(cell: Cell, problems: Map<Invariant, List<String>>,
        exception: KnownException? = knownExceptions[cell.page.name to cell.surface.name]) {
        if (exception == null) {
            assertTrue(problems.isEmpty(), report(cell, problems))
            return
        }
        val unexpected = problems.filterKeys { it !in exception.kinds }
        assertTrue(unexpected.isEmpty(), "${report(cell, unexpected)}\n$cell has problem kinds not listed under #${exception.issue}")
        val clean = exception.kinds - problems.keys
        assertTrue(clean.isEmpty(), "$cell is listed under #${exception.issue} for ${clean.joinToString { it.broken }} but is clean; remove it from the exception table")
    }

    @Test fun aListedCellThatBecomesCleanFailsTheCheck() {
        val cell = Cell(Surfaces.phone, PageCatalog.pages.first { it.name == "pin" })
        val failure = assertFails { verifyProblems(cell, emptyMap(), KnownException(2307, setOf(Invariant.TextFits))) }
        assertTrue(failure.message?.contains("#2307") == true, failure.message)
    }

    @Test fun aListedCellWithAnUnlistedKindFailsTheCheck() {
        val cell = Cell(Surfaces.phone, PageCatalog.pages.first { it.name == "pin" })
        val failure = assertFails { verifyProblems(cell, mapOf(Invariant.Overlap to listOf("a b")), KnownException(2307, setOf(Invariant.TextFits))) }
        assertTrue(failure.message?.contains("not listed under #2307") == true, failure.message)
    }

    @Test fun ellipsizedTextWithoutAllowanceFailsTheCheck() {
        val problems = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(90.dp)) {
                        Text("Português (Brasil)", fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        assertTrue(problems[Invariant.NoEllipsis].orEmpty().isNotEmpty(), "expected ellipsized text without allowsTruncation to fail")
    }

    @Test fun explicitlyAllowedTruncationPassesTheCheck() {
        val text = "A very long media title that truncates"
        val disallowed = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(90.dp)) {
                        Text(text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        assertTrue(disallowed[Invariant.NoEllipsis].orEmpty().isNotEmpty(), "precondition: the fixture must actually truncate")
        val allowed = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(90.dp)) {
                        Text(text, Modifier.allowsTruncation("long media title"),
                            fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        assertTrue(allowed[Invariant.NoEllipsis].orEmpty().isEmpty(), "expected allowsTruncation text to pass, got ${allowed[Invariant.NoEllipsis]}")
    }

    @Test fun anOverlappingTextPairFailsTheCheck() {
        val problems = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Text("First line", Modifier.offset(y = 20.dp), fontSize = 16.sp)
                    Text("Second line", Modifier.offset(y = 24.dp), fontSize = 16.sp)
                }
            }
        }
        assertTrue(problems[Invariant.Overlap].orEmpty().isNotEmpty(), "expected two overlapping texts to fail the overlap check")
    }

    @Test fun aBadgeOnAPosterPassesTheCheck() {
        val problems = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.size(120.dp).pointerClickable(onClick = {})) {
                        Box(Modifier.fillMaxSize().background(Color(0xFF444444)))
                        Text("4K", Modifier.offset(x = 8.dp, y = 8.dp), fontSize = 14.sp)
                    }
                }
            }
        }
        assertTrue(problems[Invariant.Overlap].orEmpty().isEmpty(), "a badge inside its poster control must pass, got ${problems[Invariant.Overlap]}")
    }

    @Test fun anOpenMenuOverThePagePassesTheCheck() {
        val problems = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Text("Page text behind the menu", Modifier.offset(x = 16.dp, y = 16.dp), fontSize = 16.sp)
                    PopoverMenu(expanded = true, onDismissRequest = {}, paneTitle = "Actions") {
                        PopoverMenuItem("Play this source", onClick = {})
                        PopoverMenuItem("Source details", onClick = {})
                    }
                }
            }
        }
        assertTrue(problems[Invariant.Overlap].orEmpty().isEmpty(), "an open menu over page text must pass, got ${problems[Invariant.Overlap]}")
    }

    @Test fun textClippedByItsWindowDoesNotOverlapWhatIsOutsideIt() {
        val problems = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(120.dp).height(40.dp).clipToBounds()) {
                        Text("A provider release title that wraps past its window", Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                            .allowsTruncation("source release text scrolls on focus"), fontSize = 16.sp, lineHeight = 20.sp, maxLines = Int.MAX_VALUE)
                    }
                    Text("Badge below", Modifier.offset(y = 50.dp), fontSize = 14.sp)
                }
            }
        }
        assertTrue(problems[Invariant.Overlap].orEmpty().isEmpty(), "text clipped by its window must not overlap outside it, got ${problems[Invariant.Overlap]}")
    }

    @Test fun clippedProviderTextNeedsItsScrollAllowance() {
        fun clipped(allow: Boolean) = inspect(Surfaces.phone) { surface ->
            surface.Themed {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(120.dp).height(40.dp).clipToBounds()) {
                        Text("A provider release title that wraps past its window",
                            Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                                .then(if (allow) Modifier.allowsTruncation("source release text scrolls on focus") else Modifier),
                            fontSize = 16.sp, lineHeight = 20.sp, maxLines = Int.MAX_VALUE)
                    }
                }
            }
        }
        assertTrue(clipped(false)[Invariant.TextFits].orEmpty().isNotEmpty(), "clipped text without an allowance fails")
        assertTrue(clipped(true)[Invariant.TextFits].orEmpty().isEmpty(), "a scrolling provider text may be clipped by its window, got ${clipped(true)[Invariant.TextFits]}")
    }

    @Test fun tvPageIgnoringCanvasScaleFailsTheCheck() {
        val problems = inspect(Surfaces.tv) { surface ->
            surface.Themed {
                Text("Source integrations", fontSize = 28.sp)
            }
        }
        assertTrue(problems[Invariant.TvScale].orEmpty().isNotEmpty(), "expected unscaled 28.sp TV text to fail TV canvas scale check")
    }

    @Test fun tvPageWithUnscaledBodyTextFailsTheCheck() {
        val problems = inspect(Surfaces.tv) { surface ->
            surface.Themed {
                Text("Settings value", fontSize = 14.sp)
            }
        }
        assertTrue(problems[Invariant.TvScale].orEmpty().isNotEmpty(), "expected unscaled 14.sp TV text to fail TV canvas scale check")
    }

    @Test fun tvPageWithOutOfScaleCanvasFontFailsTheCheck() {
        val problems = inspect(Surfaces.tv) { surface ->
            surface.Themed {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val scale = maxWidth / 1920.dp
                    Text("Oversized heading", fontSize = (120 * scale).sp)
                }
            }
        }
        assertTrue(problems[Invariant.TvScale].orEmpty().isNotEmpty(), "expected 120px TV canvas font to fail TV type scale check")
    }

    @Test fun tvPageUsingCanvasScalePassesTheCheck() {
        val problems = inspect(Surfaces.tv) { surface ->
            surface.Themed {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val scale = maxWidth / 1920.dp
                    Text("Source integrations", fontSize = (28 * scale).sp)
                }
            }
        }
        assertTrue(problems[Invariant.TvScale].orEmpty().isEmpty(), "expected properly scaled TV text to pass, got ${problems[Invariant.TvScale]}")
    }

    private enum class Invariant(val broken: String) {
        TextFits("cut or clipped texts"), OnScreen("texts past the screen edge"), NoEllipsis("unallowed truncated texts"),
        TvScale("TV scale violations"), FontFamily("texts without a font family"),
        Overlap("texts drawn over each other or over a control they do not belong to")
    }

    private fun inspect(surface: TestSurface, captureName: String? = null, content: @Composable (TestSurface) -> Unit): Map<Invariant, List<String>> {
        val scene = surface.scene(deterministicImages) { content(surface) }
        try {
            settle(scene)
            captureName?.let { scene.capture("VIPTV_PAGES_CAPTURE_DIR", surface, it, SETTLE_FRAMES * FRAME_NANOS) }
            val screen = Rect(0f, 0f, surface.width.toFloat(), surface.height.toFloat())
            val referenceFonts = if (surface.television && surface.fontScale == 1f && surface.tvTextScale == 1f && surface.density != 1f) {
                tvReferenceFonts(surface, content)
            } else null
            val problems = textNodes(scene).flatMap { (text, ancestors) ->
                problemsFor(surface, screen, text, ancestors, referenceFonts)
            }.distinct()
            return (problems + overlapProblems(scene, surface).map { Invariant.Overlap to it })
                .groupBy({ it.first }, { it.second })
        } finally { scene.close() }
    }

    private data class Placed(val node: SemanticsNode, val ancestors: List<SemanticsNode>, val layer: String)

    private fun placedNodes(scene: ImageComposeScene): List<Placed> {
        fun visit(node: SemanticsNode, ancestors: List<SemanticsNode>, layer: String): List<Placed> {
            val pane = node.config.getOrNull(SemanticsProperties.PaneTitle)?.takeIf { it.isNotBlank() }
            val overlay = node.config.contains(OverlaysContentKey)
            val next = if (pane == null && !overlay) layer else "$layer/layer:${node.id}"
            return listOf(Placed(node, ancestors, next)) + node.children.flatMap { visit(it, ancestors + node, next) }
        }
        return scene.semanticsOwners.flatMapIndexed { index, owner -> visit(owner.unmergedRootSemanticsNode, emptyList(), "layer$index") }
    }

    private fun SemanticsNode.drawnRect() = Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)

    private fun Rect.overlapArea(other: Rect): Float {
        val width = minOf(right, other.right) - maxOf(left, other.left)
        val height = minOf(bottom, other.bottom) - maxOf(top, other.top)
        return if (width > 1f && height > 1f) width * height else 0f
    }

    private fun Rect.overlapRect(other: Rect) = Rect(
        maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))

    private fun firstText(node: SemanticsNode): String? {
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }?.let { return it }
        for (child in node.children) firstText(child)?.let { return it }
        return null
    }

    private fun controlName(node: SemanticsNode): String =
        firstText(node)?.let { "control \"${it.replace('\n', ' ').take(48)}\"" }
            ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") { it }?.takeIf { it.isNotBlank() }
                ?.let { "control \"${it.replace('\n', ' ').take(48)}\"" }
            ?: node.config.getOrNull(SemanticsProperties.TestTag)?.let { "control #$it" }
            ?: "a control"

    private fun overlapProblems(scene: ImageComposeScene, surface: TestSurface): List<String> {
        val screen = Rect(0f, 0f, surface.width.toFloat(), surface.height.toFloat())
        val placed = placedNodes(scene)
        fun shown(entry: Placed, rect: Rect): Boolean {
            val node = entry.node
            if (!node.layoutInfo.isPlaced || node.size.width <= 0 || node.size.height <= 0 || !screen.overlaps(rect)) return false
            return entry.ancestors.none { it.scrolls() && !it.boundsInRoot.containsRect(rect) }
        }
        val texts = placed.filter { entry ->
            entry.node.config.contains(SemanticsProperties.Text) && entry.node.config.contains(SemanticsActions.GetTextLayoutResult) &&
                entry.node.label().isNotBlank() && shown(entry, entry.node.drawnRect())
        }
        val screenArea = surface.width.toFloat() * surface.height
        val controls = placed.filter { entry ->
            val bounds = entry.node.boundsInRoot
            entry.node.config.contains(SemanticsActions.OnClick) && bounds.width > 0f && bounds.height > 0f &&
                screen.overlaps(bounds) && bounds.width * bounds.height < screenArea * 0.8f
        }
        val found = mutableListOf<String>()
        for (first in texts.indices) for (second in first + 1 until texts.size) {
            val a = texts[first]
            val b = texts[second]
            if (a.layer != b.layer) continue
            val rect = a.node.boundsInRoot.overlapRect(b.node.boundsInRoot)
            if (a.node.boundsInRoot.overlapArea(b.node.boundsInRoot) > 0f) {
                found += "\"${a.node.label().replace('\n', ' ').take(48)}\" overlaps \"${b.node.label().replace('\n', ' ').take(48)}\" at $rect"
            }
        }
        for (text in texts) {
            val rect = text.node.boundsInRoot
            val own = text.ancestors.mapTo(hashSetOf()) { it.id }
            own += text.node.id
            for (control in controls) {
                if (control.layer != text.layer || control.node.id in own) continue
                if (text.node.children.any { it.id == control.node.id }) continue
                val overlap = rect.overlapRect(control.node.boundsInRoot)
                if (rect.overlapArea(control.node.boundsInRoot) > 0f) {
                    found += "\"${text.node.label().replace('\n', ' ').take(48)}\" overlaps ${controlName(control.node)} at $overlap"
                }
            }
        }
        return found.distinct()
    }

    private fun tvReferenceFonts(surface: TestSurface, content: @Composable (TestSurface) -> Unit): Map<String, Set<Float>> {
        val reference = TestSurface("${surface.name}-1x", surface.width, surface.height, 1f, FormFactor.Television)
        val scene = reference.scene(deterministicImages) { content(reference) }
        return try {
            settle(scene)
            val fonts = mutableMapOf<String, MutableSet<Float>>()
            for ((node, _) in textNodes(scene)) {
                if (!node.config.contains(SemanticsProperties.Text) || !node.config.contains(SemanticsActions.GetTextLayoutResult)) continue
                val label = node.label()
                if (label.isBlank()) continue
                val layout = node.layout() ?: continue
                fonts.getOrPut(label) { mutableSetOf() } += layout.fontPx()
            }
            fonts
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

    private fun problemsFor(
        surface: TestSurface,
        screen: Rect,
        text: SemanticsNode,
        ancestors: List<SemanticsNode>,
        referenceFonts: Map<String, Set<Float>>?,
    ): List<Pair<Invariant, String>> {
        if (!text.config.contains(SemanticsProperties.Text) || !text.config.contains(SemanticsActions.GetTextLayoutResult)) return emptyList()
        val label = text.label()
        if (label.isBlank() || text.boundsInRoot.height <= 0f || text.boundsInRoot.width <= 0f) return emptyList()
        val drawn = Rect(text.positionInRoot.x, text.positionInRoot.y, text.positionInRoot.x + text.size.width, text.positionInRoot.y + text.size.height)
        if (!screen.overlaps(drawn)) return emptyList()
        if (ancestors.any { it.scrolls() && !it.boundsInRoot.containsRect(drawn) }) return emptyList()
        val layout = text.layout() ?: return emptyList()
        val name = "\"${label.replace('\n', ' ').take(48)}\""
        val found = mutableListOf<Pair<Invariant, String>>()
        val truncationAllowed = !text.config.getOrNull(TruncationReasonKey).isNullOrBlank()
        if (!screen.containsRect(drawn)) {
            found += Invariant.OnScreen to "$name runs past the screen edge ($drawn)"
        }
        when {
            layout.size.height < layout.multiParagraph.height - 1f ->
                found += Invariant.TextFits to "$name is cut vertically (${layout.size.height} of ${layout.multiParagraph.height} px)"
            !truncationAllowed && text.boundsInRoot.height < text.size.height - 1f ->
                found += Invariant.TextFits to "$name is clipped by its container (${text.boundsInRoot.height} of ${text.size.height} px shown)"
            layout.overflowsWidth() ->
                found += Invariant.TextFits to "$name overflows its width (${layout.size.width} px)"
            surface.television && layout.lineSpacing() > MAX_LINE_SPACING ->
                found += Invariant.TextFits to "$name sits in a line ${"%.1f".format(layout.lineSpacing())}x its font size"
        }
        val truncated = (0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines
        if (truncated && !truncationAllowed) {
            found += Invariant.NoEllipsis to "$name is truncated without allowsTruncation (${layout.lineCount}/${layout.layoutInput.maxLines} lines, ${layout.layoutInput.overflow})"
        }
        val family = layout.layoutInput.style.fontFamily
        if (family == null || family == FontFamily.Default) {
            found += Invariant.FontFamily to "$name draws in the platform default font"
        }
        if (surface.television) {
            val fontPx = layout.fontPx()
            val canvasPx = fontPx / (surface.fontScale * surface.tvTextScale)
            if (canvasPx < TV_MIN_CANVAS_PX || canvasPx > TV_MAX_CANVAS_PX) {
                found += Invariant.TvScale to "$name renders at ${"%.1f".format(canvasPx)}px on the 1920px TV canvas (expected ${TV_MIN_CANVAS_PX.toInt()}..${TV_MAX_CANVAS_PX.toInt()}px)"
            }
            val expected = referenceFonts?.get(label)
            if (expected != null && expected.none { abs(fontPx - it) <= TV_SCALE_TOLERANCE_PX }) {
                found += Invariant.TvScale to "$name renders at ${"%.1f".format(fontPx)}px at ${surface.density}x density vs ${expected.joinToString("/") { "%.1f".format(it) }}px at 1x"
            }
        }
        return found
    }

    private fun TextLayoutResult.fontPx(): Float = with(layoutInput.density) { layoutInput.style.fontSize.toPx() }

    private fun TextLayoutResult.lineSpacing(): Float = multiParagraph.height / lineCount / fontPx()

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
        const val TV_MIN_CANVAS_PX = 14.5f
        const val TV_MAX_CANVAS_PX = 108f
        const val TV_SCALE_TOLERANCE_PX = 1.5f
    }
}
