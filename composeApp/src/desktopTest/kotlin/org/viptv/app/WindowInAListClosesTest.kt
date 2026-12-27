@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupPositionProvider
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.InputDialog
import org.viptv.app.components.InputMenu
import org.viptv.app.components.InputPopup
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

private val WINDOW = Color(0xFFFF00FF)

@RunWith(CaseRunner::class)
class WindowInAListClosesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    enum class Shown(val fadesOut: Boolean = false, val window: @Composable () -> Unit) {
        Popup(window = { InputPopup({}) { Panel() } }),
        PlacedPopup(window = { InputPopup(OnTheCard, {}) { Panel() } }),
        Menu(window = { InputMenu(true, {}, containerColor = WINDOW) { Panel() } }),
        PopupWithAMenu(window = { InputPopup({}) { Panel(); InputMenu(true, {}, containerColor = WINDOW) { Panel() } } }),
        Dialog(window = { InputDialog({}, DialogProperties(animateTransition = false)) { Panel() } }),
        AlertDialog(fadesOut = true, window = { InputAlertDialog({}, { Panel() }, containerColor = WINDOW) }),
    }

    enum class ClosedBy { AWrite, ASideEffect, ALaunchedEffect }

    data class Case(val shown: Shown, val closedBy: ClosedBy, val newList: Boolean) {
        override fun toString() = "$shown closed by $closedBy${if (newList) ", new list" else ""}"
    }

    data class PageEnd(val shown: Shown, val justClosed: Boolean) {
        override fun toString() = "$shown ${if (justClosed) "just closed" else "still open"}"
    }

    private val pageEnds = Shown.entries.flatMap { shown -> listOf(false, true).map { PageEnd(shown, it) } }
    private val withANewList = Shown.entries.flatMap { shown -> ClosedBy.entries.map { Case(shown, it, newList = true) } }
    private val cases = Shown.entries.flatMap { shown -> ClosedBy.entries.flatMap { by -> listOf(true, false).map { Case(shown, by, it) } } }

    @Test @Each("cases") fun theMouseMovesBeforeTheNextFrame(case: Case) = closes(case) {
        repeat(EVENT_TURNS) { pumpSceneEvents() }
        scene.sendPointerEvent(PointerEventType.Move, Offset(300f, 200f), timeMillis = millis())
    }

    @Test @Each("withANewList") fun theNextFrameComesFirst(case: Case) = closes(case) {}

    @Test @Each("pageEnds") fun thePageClosesWithItsWindow(end: PageEnd) {
        val page = Page(Case(end.shown, ClosedBy.AWrite, newList = true))
        with(page) {
            try {
                frame = scene.renderUntil(from = frame, what = "the open window") { windowPixels() > 0 }
                assertTrue(panels.open > 0, "the window's content is running")
                if (end.justClosed) {
                    close()
                    windowPixels()
                    assertTrue(closed, "the card no longer shows the window")
                }
            } finally {
                scene.close()
            }
            repeat(EVENT_TURNS) { pumpSceneEvents() }
            assertEquals(0, scene.semanticsOwners.size, "the window's layer is gone with the page")
            assertEquals(0, panels.open, "nothing in the window is left running")
        }
    }

    private fun closes(case: Case, beforeTheNextFrame: Page.() -> Unit) = Page(case).run {
        try {
            frame = scene.renderUntil(from = frame, what = "the open window") { windowPixels() > 0 }
            scene.sendKeyEvent(KeyEvent(Key.A, KeyEventType.KeyDown))
            assertEquals(0, keys, "the open window has the keyboard")

            if (case.closedBy == ClosedBy.AWrite) close() else { closing = true; windowPixels() }
            beforeTheNextFrame()
            val left = windowPixels()
            assertTrue(closed, "the card no longer shows the window")
            if (!case.shown.fadesOut) {
                assertEquals(0, left, "nothing of the window is drawn once the card has closed it")
                scene.sendKeyEvent(KeyEvent(Key.A, KeyEventType.KeyDown))
                assertEquals(1, keys, "the page has the keyboard back")
                press(Offset(300f, 200f))
                assertEquals(1, presses, "the page takes presses again")
            }

            frame = scene.renderUntil(from = frame, what = "the page alone") { windowPixels() == 0 && scene.semanticsOwners.size == 1 }
            val before = presses
            press(Offset(20f, 20f))
            assertEquals(before + 1, presses, "the place of the window takes presses again")
        } finally {
            scene.close()
        }
    }

    private class Page(private val case: Case) {
        var frame = 0L
        var closing by mutableStateOf(false)
        var closed = false
        var keys = 0
        var presses = 0
        val panels = Panels()
        private var cards by mutableStateOf(listOf("a", "b", "c"))
        private var open by mutableStateOf(true)
        private val focus = FocusRequester()

        val scene = uiScene(600, 400) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().onKeyEvent { if (it.key == Key.A) keys++; true }.focusRequester(focus).focusable()
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent().type == PointerEventType.Press) presses++ } }) {
                    LazyColumn { item { LazyRow { items(cards, key = { it }) { card ->
                        Box(Modifier.size(100.dp)) {
                            if (card == "a" && open) {
                                DisposableEffect(Unit) { onDispose { closed = true } }
                                CompositionLocalProvider(LocalPanels provides panels) { case.shown.window() }
                            }
                        }
                    } } } }
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
                val closing = closing
                if (case.closedBy == ClosedBy.ASideEffect) SideEffect { if (closing) close() }
                if (case.closedBy == ClosedBy.ALaunchedEffect) LaunchedEffect(closing) { if (closing) close() }
            }
        }

        fun close() {
            if (case.newList) cards = listOf("a", "b", "c", "d")
            open = false
        }

        fun millis() = frame * FRAME_NANOS / 1_000_000L

        fun windowPixels(): Int {
            val pixels = scene.render(frame++ * FRAME_NANOS).use { it.toComposeImageBitmap().toPixelMap() }
            return (0 until pixels.width step 5).sumOf { x -> (0 until pixels.height step 5).count { y -> pixels[x, y] == WINDOW } }
        }

        fun press(at: Offset) = listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)
            .forEach { scene.sendPointerEvent(it, at, timeMillis = millis()) }
    }

    private companion object {
        // Compose hears of a state write only after several turns of the event loop.
        const val EVENT_TURNS = 5
    }
}

private class Panels { var open = 0 }

private val LocalPanels = staticCompositionLocalOf { Panels() }

@Composable private fun Panel() {
    val panels = LocalPanels.current
    DisposableEffect(panels) { panels.open++; onDispose { panels.open-- } }
    Box(Modifier.size(60.dp).background(WINDOW))
}

private object OnTheCard : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset(anchorBounds.left, anchorBounds.top)
}
