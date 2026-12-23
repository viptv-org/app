@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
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

@TestTimeout(300)
class TvCornerCardsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Scene(textScale: Float) : Closeable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val controller = ApplicationController(scope, NoSession)
        private val platform = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }
        private var updater by mutableStateOf(AppUpdater(platform, scope) { "https://viptv.example/update.json" })
        private val allowed = mutableStateOf(false)
        private var frame = 0L
        private var focusManager: FocusManager? = null
        private var dispatcher: androidx.navigationevent.NavigationEventDispatcher? = null
        private val scene: ImageComposeScene

        init {
            requireUiThread()
            scene = ImageComposeScene(1920, 1080, Density(1f)) {
                CompositionLocalProvider(LocalDensity provides Density(1f, textScale)) {
                    focusManager = LocalFocusManager.current
                    dispatcher = androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
                    AppWithUpdates(updater, television = true, promptAllowed = allowed.value) {
                        App(television = true, providedController = controller, manageControllerLifecycle = false)
                    }
                }
            }
        }

        fun frames(count: Int = 1) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }

        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.filter { it.layoutInfo.isPlaced }

        private fun label(node: SemanticsNode): String = buildList {
            fun collect(n: SemanticsNode) {
                addAll(n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
                addAll(n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
                n.config.getOrNull(SemanticsProperties.TestTag)?.let(::add)
                n.children.forEach(::collect)
            }
            collect(node)
        }.joinToString(" ")

        fun bounds(tag: String): androidx.compose.ui.geometry.Rect? {
            scene.semanticsOwners.toList().forEachIndexed { index, owner ->
                val node = owner.getAllSemanticsNodes(false).firstOrNull {
                    it.layoutInfo.isPlaced && it.config.getOrNull(SemanticsProperties.TestTag) == tag
                } ?: return@forEachIndexed
                return androidx.compose.ui.geometry.Rect(node.positionInRoot.x, node.positionInRoot.y,
                    node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height)
            }
            return null
        }

        fun focused(): SemanticsNode? = scene.semanticsOwners.toList().asReversed().firstNotNullOfOrNull { owner ->
            owner.getAllSemanticsNodes(false).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        }

        fun ownersFocused(): String = scene.semanticsOwners.toList().joinToString(" | ") { owner ->
            owner.getAllSemanticsNodes(false).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
                .joinToString(",") { it.config.getOrNull(SemanticsProperties.TestTag) ?: label(it).take(20) }
        }

        fun focusedLabel(): String = focused()?.let(::label).orEmpty()

        fun shows(tag: String) = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) { "timed out waiting for $what (focus: ${focusedLabel()}, owners: ${ownersFocused()}, update=${bounds("app-update-prompt")}, crash=${bounds("crash-report-prompt")})" }
                frames(2)
            }
        }

        fun open() {
            controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = PreviewData.profile.id,
                profiles = PreviewData.profiles, home = PreviewData.home, detail = PreviewData.detail)
            until("the TV Home") { nodes().any { label(it).contains("Movies") } }
            until("the Home focus") { focused() != null }
            frames(150)
        }

        fun focus(label: String) {
            val node = nodes().first { label(it) == label && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$label takes focus")
            frames(4)
        }

        fun focusTag(tag: String) {
            val node = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == tag && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$tag takes focus")
            frames(4)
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
            controller.job?.cancel()
            scope.cancel()
        }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun bothCardsFit(update: androidx.compose.ui.geometry.Rect, crash: androidx.compose.ui.geometry.Rect) {
        assertTrue(update.right == crash.right, "same right edge: $update, $crash")
        assertTrue(crash.top >= update.bottom, "the crash card sits below the update card: $update, $crash")
        listOf(update, crash).forEach { card ->
            assertTrue(card.left >= 96f - .5f && card.top >= 96f - .5f, "inside the top-left edge: $card")
            assertTrue(card.right <= 1920f - 96f + .5f && card.bottom <= 1080f + .5f, "inside the page edges: $card")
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
            val update = assertNotNull(scene.bounds("app-update-prompt"))
            val crash = assertNotNull(scene.bounds("crash-report-prompt"))
            bothCardsFit(update, crash)

            scene.press(Key.DirectionDown)
            assertEquals("crash-report-send", scene.focused()?.config?.getOrNull(SemanticsProperties.TestTag),
                "Down moves from the upper card to the lower card, focused ${scene.focusedLabel()}")
            scene.press(Key.Back)
            assertNull(scene.bounds("crash-report-prompt"), "Back closes the focused crash card")
            assertNotNull(scene.bounds("app-update-prompt"), "Back leaves the update card up")
            scene.until("focus on the update card") { scene.focusedLabel().contains("Update") }

            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"), "Back closes the update card")
            scene.until("focus back on the page") { scene.focusedLabel() == "Movies" }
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
            assertEquals("crash-report-send", scene.focused()?.config?.getOrNull(SemanticsProperties.TestTag),
                "Down moves from the upper card to the lower card, focused ${scene.focusedLabel()}")
            scene.press(Key.DirectionUp)
            assertTrue(scene.focusedLabel().contains("Update"), "Up returns to the upper card, focused ${scene.focusedLabel()}")

            scene.press(Key.DirectionDown)
            scene.press(Key.Back)
            assertNull(scene.bounds("crash-report-prompt"), "Back closes the focused crash card")
            assertNotNull(scene.bounds("app-update-prompt"), "Back leaves the update card up")
            scene.until("focus on the update card") { scene.focusedLabel().contains("Update") }

            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"), "Back closes the update card")
            scene.until("focus back on the page") { scene.focusedLabel() == "Movies" }
        }
    }

    @Test fun bothCardsStackInTheCornerAtTextSize1() = updateFirst(1f)
    @Test fun bothCardsStackInTheCornerAtTextSize13() = updateFirst(1.3f)
    @Test fun bothCardsStackInTheCornerAtTextSize2() = updateFirst(2f)
    @Test fun crashFirstAtTextSize1() = crashFirst(1f)
    @Test fun crashFirstAtTextSize13() = crashFirst(1.3f)
    @Test fun crashFirstAtTextSize2() = crashFirst(2f)

    @Test fun theLowerCardWaitsWhileTheUpperCardLeavesItNoRoom() {
        val scale = 3f
        Scene(scale).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            val crashAlone = assertNotNull(scene.bounds("crash-report-prompt"))
            assertTrue(crashAlone.bottom <= 1080f + .5f, "the crash card alone fits: $crashAlone")

            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            val update = assertNotNull(scene.bounds("app-update-prompt"))
            assertTrue(update.bottom <= 1080f + .5f, "the update card fits: $update")
            assertFalse(scene.shows("crash-report-prompt"), "the crash card waits while there is no room below the update card")

            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"), "Back closes the update card")
            scene.until("the crash card to come back") { scene.bounds("crash-report-prompt") != null }
            val crash = assertNotNull(scene.bounds("crash-report-prompt"))
            assertTrue(crash.bottom <= 1080f + .5f, "the crash card fits once the update card is gone: $crash")
            scene.until("focus on the crash card") {
                scene.focused()?.config?.getOrNull(SemanticsProperties.TestTag) == "crash-report-send"
            }
        }
    }

    @Test fun closingTheOnlyCardReturnsFocusToThePage() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.update()
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.press(Key.Back)
            assertNull(scene.bounds("app-update-prompt"))
            scene.until("focus back on the page") { scene.focusedLabel() == "Movies" }
        }
    }

    @Test fun capturesBothCardsInTheCorner() {
        if (System.getenv("VIPTV_TV_CORNER_CAPTURE_DIR") == null) return
        for ((name, scale) in listOf("text1.0" to 1f, "text1.3" to 1.3f, "text2.0" to 2f)) Scene(scale).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.update()
            scene.until("both cards") { scene.bounds("app-update-prompt") != null && scene.bounds("crash-report-prompt") != null }
            scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
            scene.capture("both-$name")
        }
    }

    @Test fun backLeavesAnUnfocusedCardAlone() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            scene.press(Key.Back)
            assertNotNull(scene.bounds("crash-report-prompt"), "Back with no card focused leaves the crash card up")
        }
    }

    @Test fun backClosesAFocusedCrashCardAlone() {
        Scene(1f).use { scene ->
            scene.open()
            scene.focus("Movies")
            scene.crash(true)
            scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
            scene.focusTag("crash-report-send")
            assertEquals("crash-report-send", scene.focused()?.config?.getOrNull(SemanticsProperties.TestTag))
            scene.press(Key.Back)
            assertNull(scene.bounds("crash-report-prompt"), "Back closes the focused crash card")
            scene.until("focus back on the page") { scene.focused()?.config?.getOrNull(SemanticsProperties.TestTag) !in setOf(
                "crash-report-send", "crash-report-dismiss", "app-update-prompt") && scene.focusedLabel().isNotEmpty() }
        }
    }
}
