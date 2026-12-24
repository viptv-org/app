@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.components.back
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.crash.CrashReport
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppWithUpdates
import java.io.Closeable
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(420)
class TvCornerCardsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Scene(textScale: Float) : Closeable {
        private val clock = ControllerClock()
        private val controller = ApplicationController(clock.scope, NoSession)
        private val updates = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val platform = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }
        private var updater by mutableStateOf(AppUpdater(platform, updates) { "https://viptv.example/update.json" })
        private val allowed = mutableStateOf(false)
        private var frame = 0L
        private var focusManager: FocusManager? = null
        private var dispatcher: androidx.navigationevent.NavigationEventDispatcher? = null
        private val scene: ImageComposeScene

        init {
            requireUiThread()
            scene = ImageComposeScene(1920, 1080, Density(2f)) {
                CompositionLocalProvider(LocalDensity provides Density(2f, textScale)) {
                    focusManager = LocalFocusManager.current
                    dispatcher = androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
                    AppWithUpdates(updater, television = true, promptAllowed = allowed.value) {
                        App(television = true, providedController = controller, manageControllerLifecycle = false)
                    }
                }
            }
        }

        fun frames(count: Int = 1) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }

        private fun nodesFor(index: Int): List<SemanticsNode> =
            scene.semanticsOwners.toList()[index].getAllSemanticsNodes(false).filter { it.layoutInfo.isPlaced }

        val nodes: List<SemanticsNode> get() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.filter { it.layoutInfo.isPlaced }

        private fun label(node: SemanticsNode): String = buildList {
            fun collect(n: SemanticsNode) {
                addAll(n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
                addAll(n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
                n.config.getOrNull(SemanticsProperties.TestTag)?.let(::add)
                n.children.forEach(::collect)
            }
            collect(node)
        }.joinToString(" ")

        private fun rect(node: SemanticsNode) = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))

        fun bounds(tag: String): Rect? {
            scene.semanticsOwners.toList().forEachIndexed { index, owner ->
                val node = owner.getAllSemanticsNodes(false).firstOrNull {
                    it.layoutInfo.isPlaced && it.config.getOrNull(SemanticsProperties.TestTag) == tag
                } ?: return@forEachIndexed
                return rect(node)
            }
            return null
        }

        private fun focusedIn(owner: Int): SemanticsNode? =
            if (scene.semanticsOwners.toList().size > owner) nodesFor(owner).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true } else null

        fun focused(): SemanticsNode? = scene.semanticsOwners.toList().indices.reversed()
            .firstNotNullOfOrNull { focusedIn(it) }

        fun focusedLabel(): String = focused()?.let(::label).orEmpty()

        fun focusedTag(): String? = focused()?.config?.getOrNull(SemanticsProperties.TestTag)

        fun pageFocusedLabel(): String? = focusedIn(0)?.let(::label)

        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) { "timed out waiting for $what (focus: ${focusedLabel()}, page: ${pageFocusedLabel()}, update=${bounds("app-update-prompt")}, crash=${bounds("crash-report-prompt")})" }
                frames(2)
            }
        }

        fun open() {
            controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = PreviewData.profile.id,
                profiles = PreviewData.profiles, home = PreviewData.home, detail = PreviewData.detail)
            until("the TV Home") { nodes.any { label(it).contains("Movies") } }
            until("the Home focus") { focused() != null }
            frames(150)
        }

        fun focus(label: String) {
            val node = nodes.first { label(it) == label && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$label takes focus")
            frames(4)
        }

        fun focusTag(tag: String) {
            val node = nodes.first { it.config.getOrNull(SemanticsProperties.TestTag) == tag && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$tag takes focus")
            frames(4)
        }

        fun candidates(): List<Pair<SemanticsNode, Rect>> = nodes.filter {
            it.config.contains(SemanticsActions.RequestFocus) && it.config.contains(SemanticsActions.OnClick) && rect(it).top > 300f
        }.map { it to rect(it) }

        fun labelOf(node: SemanticsNode): String = label(node)

        fun focusBelow(tag: String): String {
            val card = assertNotNull(bounds(tag))
            val node = assertNotNull(nodes.firstOrNull { node ->
                node.config.contains(SemanticsActions.RequestFocus) && node.config.contains(SemanticsActions.OnClick) && rect(node).let {
                    it.top > card.bottom && it.left < card.right && it.right > card.left
                }
            }, "no page control below $tag")
            val name = label(node)
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$name takes focus")
            frames(4)
            return name
        }

        fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            val direction = when (key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                else -> null
            }
            if (!consumed) {
                if (direction != null) requireNotNull(focusManager).moveFocus(direction)
                else if (key == Key.Back) requireNotNull(dispatcher).back()
            }
            frames(4)
        }

        fun crash(up: Boolean) {
            controller.mutable.value = controller.state.value.copy(pendingCrashReport = if (up) CrashReport() else null)
            frames(2)
        }

        fun update() {
            updater.foreground(playing = false)
            allowed.value = true
            frames(2)
        }

        fun updateGone() {
            allowed.value = false
            frames(2)
        }

        fun capture(name: String) {
            val dir = System.getenv("VIPTV_TV_CORNER_CAPTURE_DIR")?.let(::File) ?: return
            dir.mkdirs()
            scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }

        override fun close() {
            scene.close()
            clock.close()
            updates.cancel()
        }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun bothCardsFit(update: Rect, crash: Rect) {
        assertTrue(update.right == crash.right, "same right edge: $update, $crash")
        assertTrue(crash.top > update.bottom, "the crash card sits below the update card: $update, $crash")
        listOf(update, crash).forEach { card ->
            assertTrue(card.left >= 96f - .5f && card.top >= 96f - .5f, "inside the top-left edge: $card")
            assertTrue(card.right <= 1920f - 96f + .5f && card.bottom <= 1080f - 96f + .5f, "inside the page edges: $card")
        }
    }

    private fun updateFirst(textScale: Float) {
        Scene(textScale).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.until("both cards") { scene.bounds("app-update-prompt") != null && scene.bounds("crash-report-prompt") != null }
            bothCardsFit(assertNotNull(scene.bounds("app-update-prompt")), assertNotNull(scene.bounds("crash-report-prompt")))

            scene.press(Key.DirectionDown)
            assertEquals("crash-report-send", scene.focusedTag(), "Down moves from the upper card to the lower card")
            scene.press(Key.Back)
            assertNull(scene.bounds("crash-report-prompt"), "Back closes the focused crash card")
            assertNotNull(scene.bounds("app-update-prompt"), "Back leaves the update card up")
            scene.until("focus on the update card") { scene.focusedLabel().contains("Update") }

            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"), "Back closes the update card")
            scene.until("focus back on the page") { scene.pageFocusedLabel() == "Movies" }
        }
    }

    private fun crashFirst(textScale: Float) {
        Scene(textScale).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            assertEquals("Movies", scene.focusedLabel(), "the crash card arrives without taking focus")

            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.until("both cards") { scene.bounds("app-update-prompt") != null && scene.bounds("crash-report-prompt") != null }
            bothCardsFit(assertNotNull(scene.bounds("app-update-prompt")), assertNotNull(scene.bounds("crash-report-prompt")))

            scene.press(Key.DirectionDown)
            assertEquals("crash-report-send", scene.focusedTag(), "Down moves from the upper card to the lower card")
            scene.press(Key.DirectionUp)
            assertTrue(scene.focusedLabel().contains("Update"), "Up returns to the upper card")

            scene.press(Key.DirectionDown)
            scene.press(Key.Back)
            assertNull(scene.bounds("crash-report-prompt"), "Back closes the focused crash card")
            assertNotNull(scene.bounds("app-update-prompt"), "Back leaves the update card up")
            scene.until("focus on the update card") { scene.focusedLabel().contains("Update") }

            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"), "Back closes the update card")
            scene.until("focus back on the page") { scene.pageFocusedLabel() == "Movies" }
        }
    }

    @Test fun bothCardsStackInTheCornerAtTextSize1() = updateFirst(1f)
    @Test fun bothCardsStackInTheCornerAtTextSize13() = updateFirst(1.3f)
    @Test fun bothCardsStackInTheCornerAtTextSize2() = updateFirst(2f)
    @Test fun crashFirstAtTextSize1() = crashFirst(1f)
    @Test fun crashFirstAtTextSize13() = crashFirst(1.3f)
    @Test fun crashFirstAtTextSize2() = crashFirst(2f)

    @Test fun rightAndLeftMoveBetweenTheUpdateButtonsAndLeaveThePageAlone() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.press(Key.DirectionRight)
            assertTrue(scene.focusedLabel().contains("Later"), "Right reaches Later, focused ${scene.focusedLabel()}")
            assertEquals("Movies", scene.pageFocusedLabel(), "Right leaves the page focus alone")
            scene.press(Key.DirectionLeft)
            assertTrue(scene.focusedLabel().contains("Update"), "Left returns to Update, focused ${scene.focusedLabel()}")
            assertEquals("Movies", scene.pageFocusedLabel())
        }
    }

    @Test fun rightAndLeftMoveBetweenTheCrashButtonsWithBothCardsUp() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.press(Key.DirectionRight)
            assertTrue(scene.focusedLabel().contains("Later"), "Right reaches Later, focused ${scene.focusedLabel()}")
            scene.press(Key.DirectionLeft)
            assertTrue(scene.focusedLabel().contains("Update"), "Left returns to Update, focused ${scene.focusedLabel()}")
            scene.press(Key.DirectionDown)
            assertEquals("crash-report-send", scene.focusedTag())
            scene.press(Key.DirectionRight)
            assertEquals("crash-report-dismiss", scene.focusedTag(), "Right reaches No")
            scene.press(Key.DirectionLeft)
            assertEquals("crash-report-send", scene.focusedTag(), "Left returns to Send report")
            assertEquals("Movies", scene.pageFocusedLabel(), "Left and Right leave the page focus alone")
        }
    }

    @Test fun crashCardAloneMovesBetweenButtonsAndReturnsToThePageControlItCameFrom() {
        Scene(1f).use { scene ->
            scene.open()
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            val origin = scene.focusBelow("crash-report-prompt")
            assertEquals(origin, scene.focusedLabel())
            scene.focusTag("crash-report-send")
            assertEquals("crash-report-send", scene.focusedTag(), "the viewer moves to the crash card")
            scene.press(Key.DirectionLeft)
            assertEquals("crash-report-send", scene.focusedTag(), "Left lands on Send report")
            scene.press(Key.DirectionRight)
            assertEquals("crash-report-dismiss", scene.focusedTag(), "Right reaches No")
            scene.press(Key.DirectionLeft)
            assertEquals("crash-report-send", scene.focusedTag(), "Left returns to Send report")
            scene.press(Key.Back)
            assertNull(scene.bounds("crash-report-prompt"), "Back closes the focused crash card")
            scene.until("focus back on $origin") { scene.focusedLabel() == origin }
        }
    }

    @Test fun theLowerCardWaitsWhileTheUpperCardLeavesItNoRoom() {
        Scene(3f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            val crashAlone = assertNotNull(scene.bounds("crash-report-prompt"))
            assertTrue(crashAlone.bottom <= 1080f - 96f + .5f, "the crash card alone fits: $crashAlone")

            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            val update = assertNotNull(scene.bounds("app-update-prompt"))
            assertTrue(update.bottom <= 1080f - 96f + .5f, "the update card fits: $update")
            assertFalse(scene.bounds("crash-report-prompt") != null, "the crash card waits while there is no room below the update card")

            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"), "Back closes the update card")
            scene.until("the crash card to come back") { scene.bounds("crash-report-prompt") != null }
            val crash = assertNotNull(scene.bounds("crash-report-prompt"))
            assertTrue(crash.bottom <= 1080f - 96f + .5f, "the crash card fits once the update card is gone: $crash")
            scene.until("focus on the crash card") { scene.focusedTag() == "crash-report-send" }
        }
    }

    @Test fun closingTheOnlyUpdateCardReturnsFocusToThePageControl() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"))
            scene.until("focus back on the page") { scene.pageFocusedLabel() == "Movies" }
        }
    }

    @Test fun backLeavesAnUnfocusedCrashCardAlone() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            scene.press(Key.Back)
            assertNotNull(scene.bounds("crash-report-prompt"), "Back with no card focused leaves the crash card up")
        }
    }

    @Test fun capturesBothCardsInTheCorner() {
        if (System.getenv("VIPTV_TV_CORNER_CAPTURE_DIR") == null) return
        for ((name, scale) in listOf("text1.0" to 1f, "text1.3" to 1.3f, "text2.0" to 2f)) {
            Scene(scale).use { scene ->
                scene.open()
                scene.focus("Movies")
                scene.crash(true)
                scene.update()
                scene.until("both cards") { scene.bounds("app-update-prompt") != null && scene.bounds("crash-report-prompt") != null }
                scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
                scene.frames(30)
                scene.capture("both-$name")
            }
            Scene(scale).use { scene ->
                scene.open()
                scene.focus("Movies")
                scene.update()
                scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
                scene.frames(30)
                scene.capture("update-alone-$name")
            }
            Scene(scale).use { scene ->
                scene.open()
                scene.crash(true)
                scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
                scene.focusBelow("crash-report-prompt")
                scene.focusTag("crash-report-send")
                scene.frames(30)
                scene.capture("crash-alone-$name")
            }
        }
    }
}
