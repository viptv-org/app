package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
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
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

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
        private fun find(text: String) = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && label(it).contains(text) }
        fun action(text: String) = checkNotNull(find(text))
        fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
        fun click(text: String) {
            frame = scene.clickWhenReady(text, from = frame) { find(text) }
            advance()
        }

        fun scrollTo(index: Int) {
            val scroll = nodes().first { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(scroll.config[SemanticsActions.ScrollToIndex].action!!.invoke(index))
            advance(4)
        }
        fun lineup() {
            advance()
            if (!tv) {
                if (!shows("Rebuild Lineup")) scrollTo(1)
                click("Rebuild Lineup")
                if (fixture.state.liveOrganize.review != null && !shows("Review missing channels")) scrollTo(2)
            }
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
                click("Regional Mix")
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
                assertTrue(action("Regional Mix").config[SemanticsProperties.Selected])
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
                key(Key.DirectionLeft)
                assertTrue(focused().orEmpty().contains("Orchard Sport"))
                key(Key.DirectionRight)
                assertTrue(focused().orEmpty().contains("Orchard Sport"))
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

    @Test fun aTouchStartedDuringASaveCannotResubmitWhenAFailureArrivesBeforeRelease() {
        Organizer(false, 390, 844).use { ui ->
            with(ui) {
                open()
                click("HBR News")
                val reply = CompletableDeferred<Unit>()
                fixture.respondToReview = { reply.await(); respond("{}", HttpStatusCode.BadRequest) }
                click("Add 1 channel")
                until("pending") { shows("Adding…") }
                val at = action("Adding…").boundsInRoot.center
                scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch)
                fixture.clock.act { reply.complete(Unit) }
                until("the failure") { shows("Could not add channels. Try again.") }
                scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Touch)
                advance()
                assertEquals(2, fixture.bodies.size)
                assertEquals(mapOf(214 to "green-2"), fixture.review.choices)
                click("Add 1 channel")
                assertEquals(3, fixture.bodies.size)
            }
        }
    }

    @Test fun tvWalksAnOffscreenListAndRestoresTheLastRowFromAdd() {
        val groups = (1..463).map { n -> Harbour.replace("214", "$n").replace("blue_1", "b$n")
            .replace("green-2", "g$n").replace("Harbour News", "Station $n") }
        Organizer(true, 1280, 720) {
            respondToReview = { respond(gapsJson(*groups.toTypedArray())) }
        }.use { ui ->
            with(ui) {
                open()
                assertTrue(shows("463 missing · 463 with suggestions"))
                assertFalse(shows("Station 463"))
                repeat(18) { key(Key.DirectionDown) }
                until("the second choice of station 9") { focused()?.contains("9 · Station 9,") == true }
                key(Key.DirectionCenter)
                assertEquals("g9", fixture.review.choices[9])
                key(Key.DirectionRight)
                assertEquals("Add 1 channel", focused())
                scrollTo(0)
                key(Key.DirectionLeft)
                until("the saved row in view") { focused()?.contains("9 · Station 9,") == true }
                key(Key.DirectionLeft)
                until("Close") { focused() == "Close" }
                key(Key.DirectionDown)
                until("first row") { focused()?.contains("1 · Station 1,") == true }
            }
        }
    }

    @Test fun thePhoneOmitsSaveForBothEmptyStatesAndReturnsToTheTabIfAccessIsRevoked() {
        Organizer(false, 360, 740, 1.5f) {
            respondToReview = { respond(gapsJson(Orchard, Lantern)) }
        }.use { ui ->
            with(ui) {
                open()
                assertTrue(shows("No suggestions available."))
                assertTrue(shows("Sources with conflicting labels are hidden."))
                assertFalse(shows("Show all missing"))
                assertFalse(shows("Add channels"))
                click("Close")
                until("the opener") { focused() == "Review missing channels" }
                fixture.respondToReview = { respond(gapsJson()) }
                click("Review missing channels")
                until("complete lineup") { shows("No channels are missing.") }
                assertFalse(shows("Add channels"))
                click("Close")
                until("second dismissal") { focused() == "Review missing channels" }
                scrollTo(2)
                fixture.respondToReview = { respond("{}", HttpStatusCode.Forbidden) }
                click("Review missing channels")
                until("refusal") { shows("You don’t have permission to change this lineup.") }
                click("Close")
                until("the restored section") { focused() == "Rebuild Lineup" }
                assertFalse(shows("Review missing channels"))
            }
        }
    }

    @Test fun failedSavesKeepTheFocusedButtonButAChangedLineupRequiresAFreshSelection() {
        Organizer(true, 1920, 1080).use { ui ->
            with(ui) {
                open()
                key(Key.DirectionDown)
                key(Key.DirectionDown)
                key(Key.DirectionCenter)
                key(Key.DirectionRight)
                fixture.respondToReview = { respond("{}", HttpStatusCode.BadRequest) }
                key(Key.DirectionCenter)
                until("the retryable failure") { shows("Could not add channels. Try again.") }
                assertEquals("Add 1 channel", focused())
                fixture.respondToReview = { respond("{}", HttpStatusCode.Conflict) }
                key(Key.DirectionCenter)
                until("a changed lineup") { shows("The lineup changed.") && focused() == "Close" }
                assertFalse(shows("Add 1 channel"))
                assertFalse(shows("Undo last addition"))
                fixture.respondToReview = { respond(gapsJson(Harbour)) }
                key(Key.DirectionDown)
                assertEquals("Refresh", focused())
                key(Key.DirectionCenter)
                until("the refreshed list") { shows("Add channels") && focused() == "Close" }
                assertTrue(fixture.review.choices.isEmpty())
                assertEquals(4, fixture.bodies.size)
            }
        }
    }

    @Test fun aDragCancelsThePressAndTheScrimDismissesJustTheSheet() {
        Organizer(false, 390, 844).use { ui ->
            with(ui) {
                open()
                val at = action("Harbour News HD").boundsInRoot.center
                val outside = Offset(90f, 52f)
                scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch)
                scene.sendPointerEvent(PointerEventType.Move, outside, type = PointerType.Touch)
                scene.sendPointerEvent(PointerEventType.Release, outside, type = PointerType.Touch)
                advance()
                assertTrue(fixture.review.choices.isEmpty())
                assertTrue(fixture.review.open)
                click("Harbour News HD")
                scene.sendPointerEvent(PointerEventType.Press, outside, type = PointerType.Touch)
                scene.sendPointerEvent(PointerEventType.Release, outside, type = PointerType.Touch)
                until("the opener") { focused() == "Review missing channels" && !fixture.review.open }
                assertTrue(fixture.review.choices.isEmpty())
                assertEquals(0, exits)
                assertEquals(1, fixture.bodies.size)
            }
        }
    }

    @Test fun olderServersHaveNoEntryAndDoNotReadASnapshot() {
        Organizer(false, 1280, 880) { catalog = "{}" }.use { ui ->
            ui.lineup()
            assertTrue(ui.shows("Curated Lineup Presets"))
            assertFalse(ui.shows("Review missing channels"))
            assertTrue(ui.fixture.bodies.isEmpty())
        }
    }

    @Test fun aLandscapeTapOnAnOffscreenStationKeepsThatPartOfTheListVisible() {
        val groups = (1..200).map { n -> Harbour.replace("214", "$n").replace("blue_1", "b$n")
            .replace("green-2", "g$n").replace("Harbour News", "Station $n") }
        Organizer(false, 844, 390, 1.5f) { respondToReview = { respond(gapsJson(*groups.toTypedArray())) } }.use { ui ->
            with(ui) {
                open()
                scrollTo(131)
                click("Station 66 HD")
                advance(12)
                assertTrue(shows("Station 66 HD"), labels().toString())
                assertEquals("b66", fixture.review.choices[66])
            }
        }
    }

    @Test fun theLargestReviewKeepsDistantRowsLazyAndTheFiftiethSelectionEditable() {
        val groups = (1..463).map { n ->
            val options = (1..8).joinToString(",") { index ->
                Blue.replace("blue_1", "s${n}_$index").replace("Blue", "Coast $index").replace("Harbour News", "Station $n")
            }
            Harbour.replace("214", "$n").replace("$Blue,$Green", options).replace("Harbour News", "Station $n")
        }
        Organizer(true, 1280, 720) { respondToReview = { respond(gapsJson(*groups.toTypedArray())) } }.use { ui ->
            with(ui) {
                open()
                for (number in 1..50) fixture.send(org.viptv.app.state.ReviewAction.Choose(number, "s${number}_1"))
                until("the fifty-channel limit") { shows("You can add up to 50 channels at a time.") }
                assertTrue(nodes().size < 100)
                key(Key.DirectionDown)
                key(Key.DirectionDown)
                key(Key.DirectionCenter)
                assertEquals("s1_2", fixture.review.choices[1])
                key(Key.DirectionRight)
                assertEquals("Add 50 channels", focused())
                scrollTo(401)
                assertTrue(action("Station 51 HD").config.contains(SemanticsProperties.Disabled))
                assertTrue(nodes().size < 100)
                key(Key.DirectionLeft)
                until("the checked row at the top") { focused()?.contains("Coast 2") == true }
                key(Key.DirectionCenter)
                assertEquals(49, fixture.review.choices.size)
                assertFalse(shows("You can add up to 50 channels at a time."))
            }
        }
    }

    @Test fun tvCanPassTheDisabledFilterAndGetBackToCloseWhileAdding() {
        Organizer(true, 1280, 720).use { ui ->
            with(ui) {
                open()
                key(Key.DirectionDown)
                key(Key.DirectionDown)
                key(Key.DirectionCenter)
                key(Key.DirectionRight)
                val finish = CompletableDeferred<Unit>()
                fixture.respondToReview = { finish.await(); respond("{}", HttpStatusCode.BadRequest) }
                key(Key.DirectionCenter)
                until("pending Add") { focused() == "Adding…" }
                key(Key.Tab)
                assertEquals("Close", focused())
                key(Key.DirectionDown)
                until("the first source below the disabled filter") { focused()?.contains("Harbour News HD") == true }
                key(Key.DirectionLeft)
                assertEquals("Close", focused())
                key(Key.Escape)
                until("only the review dismissed") { !fixture.review.open }
                fixture.clock.act { finish.complete(Unit) }
                assertEquals(0, exits)
                assertEquals(2, fixture.bodies.size)
            }
        }
    }
}
