package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.viptv.app.ListRemovalHost.Companion.continueCard
import org.viptv.app.ListRemovalHost.Companion.libraryCard
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.settings.TvDialogPanelTag
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.app.theme.Palette
import org.junit.Rule
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import kotlinx.coroutines.runBlocking
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvListRemovalFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun tvContinueWatchingHoldsACardToReachTheRemoveActionAndConfirmsIt(): Unit = runBlocking {
        val removed = mutableListOf<Card>()
        Page {
            ContinueWatchingSegment(ContinueWatchingPage(listOf(continueCard(1), continueCard(2)), loaded = true), television = true,
                play = {}, open = {}, more = null, retry = {}, home = {}, remove = { removed += it })
        }.use { page ->
            page.until("the first card") { page.focusedText()?.startsWith("Show 01") == true }
            page.hold("Remove from Continue Watching")
            page.click("Remove from Continue Watching")
            page.until("the confirmation") { page.texts().any { it == "Remove from Continue Watching?" } }
            assertTrue(page.texts().any { it.contains("Watched history is preserved.") })
            page.click("Remove")
            assertEquals(listOf(continueCard(1)), removed)
        }
    }

    @Test fun tvHomeAsksToRemoveFromContinueWatchingInTheTvDialog(): Unit = runBlocking {
        val removed = mutableListOf<Card>()
        val row = HomeRow(id = "continue", title = "Continue Watching", provider_id = "fixture", state = RowState.READY,
            cards = listOf(continueCard(1), continueCard(2)))
        val home = HomeSnapshot(ListRemovalHost.scope, 1, hero = null, featured = emptyList(), rows = listOf(row), complete = true)
        Page {
            TvHomeScreen(home, open = {}, play = {}, retry = {}, navigate = {}, profile = null, busy = false,
                removeContinueWatching = { removed += it })
        }.use { page ->
            page.until("the Continue Watching card") { page.nodes().any { it.config.contains(SemanticsActions.RequestFocus) && page.text(it).contains("Show 01") } }
            page.focusFirstCard()
            page.hold("Remove from Continue Watching")
            page.click("Remove from Continue Watching")
            page.until("the confirmation panel") { page.hasTag(TvDialogPanelTag) && page.texts().any { it == "Remove from Continue Watching?" } }
            page.until("the TV dialog takes focus on Cancel") { page.panelFocus()?.contains("Cancel") == true }
            page.click("Remove")
            assertEquals(listOf(continueCard(1)), removed)
        }
    }

    @Test fun tvMyListHoldsACardToReachTheRemoveActionAndConfirmsIt(): Unit = runBlocking {
        val removed = mutableListOf<Card>()
        Page {
            TvLibraryScreen(listOf(libraryCard(1), libraryCard(2)), available = true, open = {}, home = {},
                remove = { removed += it })
        }.use { page ->
            page.focusCard("Show 01")
            page.hold("Remove from My List")
            page.click("Remove from My List")
            page.until("the confirmation") { page.texts().any { it == "Remove from My List?" } }
            page.click("Remove")
            assertEquals(listOf(libraryCard(1)), removed)
        }
    }

    @Test fun anEmptiedMyListLeavesTheRemoteOnItsSegment() {
        val empty = LibrarySnapshot(ListRemovalHost.scope, 1, defaultLibraryQuery(), emptyList(), complete = true,
            availability = Availability.AVAILABLE)
        Page {
            TvLibraryScreen(emptyList(), available = true, open = {}, home = {}, snapshot = empty, remove = {})
        }.use { page ->
            page.until("the empty state") { page.texts().any { it.contains("Your list is empty.") } }
            page.until("the remote on the My List segment") {
                page.focusedText()?.contains("My List") == true || page.nodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true &&
                        node.children.any { page.text(it).contains("My List") }
                }
            }
        }
    }

    @Test fun theRemoveActionActsOnTheCardTheViewerHeld(): Unit = runBlocking {
        val removed = mutableListOf<Card>()
        Page {
            ContinueWatchingSegment(ContinueWatchingPage((1..4).map { continueCard(it) }, loaded = true), television = true,
                play = {}, open = {}, more = null, retry = {}, home = {}, remove = { removed += it })
        }.use { page ->
            page.until("the first card") { page.focusedText()?.startsWith("Show 01") == true }
            page.press(Key.DirectionRight, 2)
            assertEquals("Show 03", page.focusedText()?.take(7))
            page.hold("Remove from Continue Watching")
            page.click("Remove from Continue Watching")
            page.until("the confirmation") { page.texts().any { it == "Remove from Continue Watching?" } }
            page.click("Remove")
            assertEquals(listOf(continueCard(3)), removed, "the held card is the one that leaves")
        }
    }

    private class Page(content: @Composable () -> Unit) : AutoCloseable {
        private var focusManager: FocusManager? = null
        private var frame = 0L
        private val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                focusManager = LocalFocusManager.current
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }.also { s -> repeat(20) { s.render(frame++ * 16_666_667L).close() } }

        fun frames(count: Int = 20) = repeat(count) { scene.renderSettlingFrame(frame++ * 16_666_667L, it, count) }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        private fun description(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
        fun texts() = nodes().map(::text)
        fun hasTag(tag: String) = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        fun panelFocus(): String? {
            val panel = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == TvDialogPanelTag } ?: return null
            val focused = flatten(panel).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true } ?: return null
            return flatten(focused).map(::text).filter { it.isNotBlank() }.joinToString(" ")
        }
        fun focusedText() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.let { text(it).ifBlank { description(it) } }

        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) { check(System.nanoTime() < deadline) { "timed out waiting for $what (focus: ${focusedText()})" }; frames(2) }
        }

        fun focusFirstCard() {
            val card = nodes().first { it.config.contains(SemanticsActions.RequestFocus) && text(it).contains("Show 01") }
            assertTrue(card.config[SemanticsActions.RequestFocus].action?.invoke() == true, "the card takes focus")
            frames()
        }

        fun focusCard(title: String) {
            until("$title on screen") { nodes().any { description(it).startsWith(title) || text(it).startsWith(title) } }
            repeat(6) {
                if (focusedText()?.startsWith(title) == true) return
                focusManager!!.moveFocus(FocusDirection.Down); frames()
            }
            assertEquals(title, focusedText()?.take(title.length), "Down walks from the filters onto $title")
        }

        // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
        fun press(key: Key, times: Int = 1) = repeat(times) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            frames()
            val direction = when (key) {
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                else -> null
            }
            if (!consumed && direction != null) { focusManager!!.moveFocus(direction); frames() }
        }

        suspend fun hold(menuItem: String) {
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
            frame = scene.awaitRender(from = frame, what = "the title menu") { texts().any { it == menuItem } }
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
            frames()
        }

        private fun subtree(node: SemanticsNode): String = flatten(node).map(::text).filter { it.isNotBlank() }.joinToString(" ")

        fun click(label: String) {
            frame = scene.clickWhenReady(what = "a clickable '$label'", from = frame, click = { node ->
                node.config[SemanticsActions.OnClick].action?.invoke()
            }) {
                nodes().filter { it.config.contains(SemanticsActions.OnClick) }
                    .firstOrNull { text(it) == label }
                    ?: nodes().filter { it.config.contains(SemanticsActions.OnClick) && subtree(it).trim() == label }
                        .minByOrNull { flatten(it).size }
            }
            frames()
        }

        override fun close() = scene.close()
    }
}
