package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.ktor.client.engine.mock.*
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.viptv.app.components.back
import org.viptv.app.features.live.LiveOrganizer
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LineupReviewUiTest {
    @get:Rule val thread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private class Organizer(val tv: Boolean, width: Int, height: Int, font: Float = 1f, setup: ReviewFixture.() -> Unit = {}) : AutoCloseable {
        val fixture = ReviewFixture().apply { setup(); load() }
        private var frame = 0L
        var exits = 0
        lateinit var window: NavigationEventDispatcher
        lateinit var pageFocus: FocusManager
        val scene = uiScene(width, height, Density(1f, font)) {
            pageFocus = LocalFocusManager.current
            window = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            ViptvTheme(tv, pointer = !tv && width >= 1200) {
                val state by fixture.controller.state.collectAsState()
                LiveOrganizer(state.liveOrganize, fixture.controller, tv) { exits++ }
            }
        }

        fun advance(count: Int = 2) {
            repeat(count) {
                fixture.clock.settle()
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
        }
        fun until(what: String, done: () -> Boolean) {
            frame = scene.renderUntil(fixture.clock, from = frame, what = { "$what: ${labels()}" }, condition = done)
        }

        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun nodes() = scene.semanticsOwners.last().rootSemanticsNode.let(::flatten)
        fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
        fun labels() = nodes().map(::label).filter(String::isNotEmpty)
        fun shows(text: String) = labels().any { it.contains(text) }
        fun action(text: String) = nodes().first { it.config.contains(SemanticsActions.OnClick) && label(it).contains(text) }
        fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
        fun click(text: String) {
            assertTrue(action(text).config[SemanticsActions.OnClick].action!!.invoke())
            advance()
        }

        fun lineup() {
            advance()
            if (!tv) click("Rebuild Lineup")
        }
        fun open() {
            lineup()
            click("Review missing channels")
            until("the review") { fixture.review.open && fixture.review.request == null && focused() == "Close" }
            advance(20)
        }
        fun down(key: Key, shift: Boolean = false) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
            if (!consumed && !fixture.review.open && key == Key.DirectionDown) pageFocus.moveFocus(FocusDirection.Down)
            advance()
        }
        fun up(key: Key, shift: Boolean = false) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift)); advance() }
        fun key(key: Key, shift: Boolean = false) { down(key, shift); up(key, shift) }
        override fun close() {
            scene.close()
            fixture.close()
        }
    }

    @Test fun theDrawerUsesTheSavedPresetAndKeepsTheHighlightWhenDismissed() {
        Organizer(false, 1280, 920).use { ui ->
            with(ui) {
                lineup()
                click("Other")
                click("Review missing channels")
                until("the loaded review") { shows("3 missing") && focused() == "Close" }
                assertTrue(shows("US Combined · 3 missing · 1 with suggestions"))
                assertTrue(shows("214 · Harbour News"))
                assertTrue(shows("Exact name · Listing now"))
                assertTrue(shows("Alternate name · No current listing"))
                assertFalse(shows("Orchard Sport"))
                assertTrue(action("Add channels").config.contains(SemanticsProperties.Disabled))
                click("Harbour News HD")
                assertTrue(shows("Add 1 channel"))
                click("Show all missing")
                assertTrue(shows("Sources with conflicting labels are hidden."))
                assertTrue(shows("No clear match."))
                assertEquals(1, fixture.bodies.size)
                key(Key.Escape)
                until("the restored opener") { focused() == "Review missing channels" && !fixture.review.open }
                assertTrue(action("Other").config[SemanticsProperties.Selected])
                assertTrue(fixture.review.choices.isEmpty())
                assertEquals(0, exits)
            }
        }
    }

    @Test fun tvHoldsCommitOnlyOnReleaseAndBackLeavesOneLayerDuringASave() {
        Organizer(true, 1280, 720).use { ui ->
            with(ui) {
                open()
                key(Key.DirectionUp)
                assertEquals("Close", focused())
                key(Key.DirectionDown)
                assertEquals("Show all missing", focused())
                key(Key.DirectionCenter)
                assertTrue(fixture.review.showAll)
                assertEquals("Show all missing", focused())
                key(Key.DirectionDown)
                assertTrue(focused().orEmpty().contains("Harbour News HD"), focused())
                repeat(3) { down(Key.DirectionCenter) }
                assertTrue(fixture.review.choices.isEmpty())
                up(Key.DirectionCenter)
                assertEquals(mapOf(214 to "blue_1"), fixture.review.choices)
                key(Key.DirectionRight)
                assertEquals("Add 1 channel", focused())
                key(Key.DirectionLeft)
                assertTrue(focused().orEmpty().contains("Harbour News HD"), focused())
                down(Key.DirectionCenter)
                key(Key.DirectionDown)
                up(Key.DirectionCenter)
                assertTrue(focused().orEmpty().contains("HBR News"), focused())
                assertEquals(mapOf(214 to "blue_1"), fixture.review.choices)
                key(Key.DirectionCenter)
                assertEquals(mapOf(214 to "green-2"), fixture.review.choices)
                key(Key.DirectionDown)
                assertTrue(focused().orEmpty().contains("Orchard Sport"), focused())
                key(Key.DirectionCenter)
                assertEquals(mapOf(214 to "green-2"), fixture.review.choices)
                key(Key.DirectionRight)
                val finish = CompletableDeferred<Unit>()
                fixture.respondToReview = { finish.await(); respond("{}", HttpStatusCode.BadRequest) }
                repeat(3) { down(Key.DirectionCenter) }
                assertEquals(1, fixture.bodies.size)
                up(Key.DirectionCenter)
                assertEquals("Adding…", focused())
                repeat(2) { key(Key.DirectionCenter) }
                assertEquals(2, fixture.bodies.size)
                repeat(3) { down(Key.Escape) }
                assertTrue(fixture.review.open)
                up(Key.Escape)
                until("the opener after dismissal") { focused() == "Review missing channels" && !fixture.review.open }
                key(Key.DirectionDown)
                val moved = focused()
                assertNotEquals("Review missing channels", moved)
                fixture.clock.act { finish.complete(Unit) }
                until("the organizer message") { shows("Could not add channels. Try again.") }
                assertEquals(moved, focused())
                assertEquals(0, exits)
                assertFalse(fixture.review.open)
                key(Key.Escape)
                assertEquals(1, exits)
            }
        }
    }

    @Test fun tabAndShiftTabStayInsideThePanelAndSpaceAndEnterToggleOnlyTheirFocusedSource() {
        Organizer(false, 1440, 900).use { ui ->
            with(ui) {
                open()
                key(Key.Tab, shift = true)
                assertTrue(focused().orEmpty().contains("HBR News"), focused())
                key(Key.Spacebar)
                assertEquals(ToggleableState.On, action("HBR News").config[SemanticsProperties.ToggleableState])
                key(Key.Tab)
                assertEquals("Add 1 channel", focused())
                key(Key.Tab)
                assertEquals("Close", focused())
                key(Key.Tab)
                key(Key.Tab)
                assertTrue(focused().orEmpty().contains("Harbour News HD"), focused())
                key(Key.Enter)
                assertEquals(mapOf(214 to "blue_1"), fixture.review.choices)
                key(Key.Spacebar)
                assertTrue(fixture.review.choices.isEmpty())
                window.back()
                until("the section after system Back") { !fixture.review.open && focused() == "Review missing channels" }
                assertEquals(0, exits)
            }
        }
    }
}
