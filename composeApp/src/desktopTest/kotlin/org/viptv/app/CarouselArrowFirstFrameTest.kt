package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.ContinueWatchingHost.Companion.card
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@RunWith(CaseRunner::class)
class CarouselArrowFirstFrameTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    enum class Layout(val width: Int, val tablet: Boolean) {
        Desktop(1280, false), WideDesktop(1440, false), Tablet(834, true), WideTablet(1280, true)
    }

    private enum class Shelf(val title: String, val cards: Int, val scrolled: Float, val back: Boolean, val forward: Boolean) {
        Start("At its start", 30, 0f, back = false, forward = true),
        Moved("Moved sideways", 30, 900f, back = true, forward = true),
        End("At its end", 30, 100_000f, back = true, forward = false),
        Short("Too short", 2, 0f, back = false, forward = false);

        fun moves(arrow: Arrow) = if (arrow == Arrow.Next) forward else back
    }

    private enum class Arrow(val label: String) { Previous("Previous items"), Next("Next items") }

    class Page(val name: String, val file: String, val content: @Composable (Layout) -> Unit)

    class Shown(val page: Page, val layout: Layout) {
        override fun toString() = "${page.name} $layout"
    }

    private fun cards(shelf: Shelf) = (1..shelf.cards).map { card(shelf.ordinal * 100 + it) }
    private val home = HomeSnapshot(Scope("server", "owner", "12", 1), 1, complete = true, rows = Shelf.entries.map {
        HomeRow(id = it.name, title = it.title, provider_id = "fixture", state = RowState.READY, cards = cards(it))
    })
    private val found = Shelf.entries.map { SearchResultRow(it.name, it.title, "addon:4", cards = cards(it)) }

    private val pages = listOf(
        Page("Home", "HomeCatalogRow.kt") { HomeScreen(home, television = false, open = {}, retry = {}, desktopChrome = !it.tablet, tablet = it.tablet) },
        Page("Search", "SearchScreen.kt") {
            SearchScreen("show", emptyList(), emptyList(), busy = false, error = null, desktop = !it.tablet, query = {}, open = {},
                editQuery = {}, searchRows = found, tablet = it.tablet)
        },
    )

    private val shown = pages.flatMap { page -> Layout.entries.map { Shown(page, it) } }

    @Test fun everyPageWithRowArrowsIsCovered() {
        val root = File("src/commonMain/kotlin/org/viptv/app")
        assertTrue(root.isDirectory, "run from the composeApp module")
        val arrows = Regex("""(?<!fun )\bCarouselArrows?\(""")
        val users = root.walkTopDown().filter { it.isFile && it.extension == "kt" && arrows.containsMatchIn(it.readText()) }.map { it.name }.toSet()
        assertEquals(users, pages.map { it.file }.toSet(), "add the page to `pages`")
    }

    @Test @Each("shown") fun arrowsComeBackAsTheyEndUp(shown: Shown) = on(shown) { stage ->
        stage.scrollShelves()
        stage.leave()
        stage.expectFirstFrameAsSettled(Shelf.entries)
    }

    @Test @Each("shown") fun arrowsOfANewPageStartAsTheyEndUp(shown: Shown) = on(shown, open = false) { stage ->
        stage.expectFirstFrameAsSettled(listOf(Shelf.Start, null, null, Shelf.Short))
    }

    @Test @Each("shown") fun aPressInTheFirstFrameMovesOnlyTheRowsThatCanMove(shown: Shown) = on(shown) { stage ->
        for (arrow in Arrow.entries) {
            stage.scrollShelves()
            stage.leave()
            stage.enter()
            val before = Shelf.entries.map(stage::position)
            Shelf.entries.forEach { stage.press(it, arrow) }
            stage.frames(120)
            for (shelf in Shelf.entries) {
                val moved = stage.position(shelf).compareTo(before[shelf.ordinal])
                val expected = if (!shelf.moves(arrow)) 0 else if (arrow == Arrow.Next) 1 else -1
                stage.expect(moved == expected) { "${shelf.title}: ${arrow.label} pressed in the first frame moved the row $moved, not $expected" }
            }
        }
    }

    private fun on(shown: Shown, open: Boolean = true, check: (Stage) -> Unit) = Stage(shown.page, shown.layout, open).use { stage ->
        stage.frames(60)
        check(stage)
        assertTrue(stage.failures.isEmpty(), stage.failures.joinToString("\n", "$shown\n"))
    }

    private class Stage(page: Page, private val layout: Layout, open: Boolean) : AutoCloseable {
        val failures = mutableListOf<String>()
        private var visiting by mutableStateOf(open)
        private var frame = 0L
        private val scene = uiScene(layout.width, 1_900) {
            ViptvTheme(pointer = !layout.tablet) {
                val routes = rememberSaveableStateHolder()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    if (visiting) routes.SaveableStateProvider("page") { page.content(layout) }
                }
            }
        }

        override fun close() = scene.close()
        fun expect(holds: Boolean, message: () -> String) { if (!holds) failures += message() }
        fun frames(count: Int) = repeat(count) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, count) }
        fun leave() { visiting = false; frames(12) }
        fun enter(): Bitmap { visiting = true; return picture() }

        private fun picture(): Bitmap = scene.render(frame++ * FRAME_NANOS).use { Bitmap.makeFromImage(it) }.also { pumpSceneEvents() }

        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.filter { it.layoutInfo.isPlaced }

        private fun arrow(shelf: Shelf, arrow: Arrow): SemanticsNode = nodes()
            .filter { it.config.contains(SemanticsActions.OnClick) && arrow.label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .sortedBy { it.boundsInRoot.top }
            .also { check(it.size == Shelf.entries.size) { "${it.size} rows show ${arrow.label}" } }[shelf.ordinal]

        private fun strip(shelf: Shelf): SemanticsNode {
            val below = arrow(shelf, Arrow.Next).boundsInRoot.center.y
            return nodes().filter { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) && it.boundsInRoot.top > below }
                .minBy { it.boundsInRoot.top }
        }

        fun position(shelf: Shelf): Float = strip(shelf).config[SemanticsProperties.HorizontalScrollAxisRange].value()

        fun scrollShelves() {
            for (by in listOf<(Shelf) -> Float>({ -100_000f }, { it.scrolled })) {
                Shelf.entries.forEach { strip(it).config[SemanticsActions.ScrollBy].action!!.invoke(by(it), 0f) }
                frames(60)
            }
        }

        fun press(shelf: Shelf, arrow: Arrow) {
            val at = arrow(shelf, arrow).boundsInRoot.center
            for (type in listOf(PointerEventType.Press, PointerEventType.Release)) scene.sendPointerEvent(type, at,
                timeMillis = frame * FRAME_NANOS / 1_000_000L,
                type = if (layout.tablet) PointerType.Touch else PointerType.Mouse,
                buttons = PointerButtons(isPrimaryPressed = type == PointerEventType.Press).takeIf { !layout.tablet },
                button = PointerButton.Primary.takeIf { !layout.tablet })
        }

        fun expectFirstFrameAsSettled(shelves: List<Shelf?>) {
            fun bounds() = Shelf.entries.map { shelf -> Arrow.entries.map { arrow(shelf, it).boundsInRoot } }
            val first = enter()
            val firstBounds = bounds()
            frames(90)
            val settled = picture()
            expect(bounds() == firstBounds) { "the arrows moved from $firstBounds to ${bounds()}" }
            for (shelf in shelves.filterNotNull()) for (arrow in Arrow.entries) {
                val at = firstBounds[shelf.ordinal][arrow.ordinal]
                val lit = brightest(settled, at) > LIT
                expect(lit == shelf.moves(arrow)) { "${shelf.title}: ${arrow.label} settled ${if (lit) "bright" else "dimmed"}" }
                expect(lit != arrow(shelf, arrow).config.contains(SemanticsProperties.Disabled)) { "${shelf.title}: ${arrow.label} looks unlike what it does" }
                expect(pixels(first, at) == pixels(settled, at)) {
                    "${shelf.title}: ${arrow.label} went from ${brightest(first, at)} to ${brightest(settled, at)} after its first frame"
                }
            }
        }

        private fun pixels(picture: Bitmap, at: Rect): List<Int> = (at.top.toInt() until at.bottom.toInt()).flatMap { y ->
            (at.left.toInt() until at.right.toInt()).map { x -> picture.getColor(x, y) }
        }

        private fun brightest(picture: Bitmap, at: Rect): Int = pixels(picture, at).maxOf { it shr 8 and 0xFF }
    }

    private companion object {
        const val LIT = 180
    }
}
