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
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.flatten
import org.viptv.app.components.PAGE_ROW_TAG
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.MediaIdentity

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(300)
class TvHistoryOpeningUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun surface(fontScale: Float) =
        TestSurface("tv", 960, 540, 2f, FormFactor.Television, fontScale = fontScale)

    private fun card(index: Int) = Card(
        MediaIdentity("invented-$index", "movie", emptyList()), provider_id = "fixture",
        title = "Invented Title %02d".format(index), badges = emptyList(),
    )

    private fun row(index: Int, day: String) = HistoryDisplay(
        HistoryEntry(card(index), 10_000L - index), day, position = 30.0, duration = 100.0, resumeActive = true,
    )

    private fun initialEntries() = (1..4).map { row(it, "Today") } + (5..8).map { row(it, "Yesterday") }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }

    private fun label(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")

    private fun focusedLabel(scene: ImageComposeScene): String =
        nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.joinToString(" ") { label(it) }

    private fun picture(scene: ImageComposeScene, frame: Long): Bitmap =
        scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }

    private fun fillColor(color: Int) = (color and 0x00FFFFFF) == 0xF4F2EE

    private fun rowBounds(picture: Bitmap): Rect? {
        val rows = (0 until picture.height).filter { y ->
            (0 until picture.width).count { x -> fillColor(picture.getColor(x, y)) } > picture.width / 3
        }
        if (rows.isEmpty()) return null
        val top = rows.min(); val bottom = rows.max()
        val mid = (top + bottom) / 2
        val columns = (0 until picture.width).filter { x -> fillColor(picture.getColor(x, mid)) }
        if (columns.isEmpty()) return null
        return Rect(columns.min().toFloat(), top.toFloat(), columns.max().toFloat(), bottom.toFloat())
    }

    private fun white(picture: Bitmap, x: Int, y: Int): Boolean {
        if (x !in 0 until picture.width || y !in 0 until picture.height) return false
        val color = picture.getColor(x, y)
        return minOf(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff) >= 250
    }

    private fun checkFill(scene: ImageComposeScene, picture: Bitmap, rect: Rect, scale: Float) {
        val focused = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
            .single { it.config.getOrNull(SemanticsProperties.Focused) == true }
        val row = flatten(focused).single { it.config.getOrNull(SemanticsProperties.TestTag) == PAGE_ROW_TAG }.box()
        val x = row.center.x.roundToInt()
        val y = row.center.y.roundToInt()
        val left = row.left.roundToInt(); val right = row.right.roundToInt() - 1
        val top = row.top.roundToInt(); val bottom = row.bottom.roundToInt() - 1
        assertTrue(rect == Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()),
            "@${scale}x: the focused row at $row must show its entire fill, saw $rect")
        assertTrue((1..12).none { white(picture, left - it, y) || white(picture, right + it, y) ||
            white(picture, x, top - it) || white(picture, x, bottom + it) },
            "@${scale}x: a second focus outline surrounds the row at $rect")
    }

    private fun heading(scene: ImageComposeScene, text: String): SemanticsNode? =
        nodes(scene).firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

    @Test fun thePageOpensWithTheDayHeadingTheFirstRowAndItsWholeFill() {
        val failures = mutableListOf<String>()
        for (scale in listOf(1f, 1.3f, 2f)) {
            val surface = surface(scale)
            val entries = initialEntries()
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        TvHistoryScreen(entries, busy = false, error = null, open = {}, clear = {})
                    }
                }
            }
            try {
                var frame = 0L
                val deadline = System.nanoTime() + 10_000_000_000L
                while (!focusedLabel(scene).contains("Invented Title 01")) {
                    check(System.nanoTime() < deadline) { "@${scale}x: focus never reached the first row: '${focusedLabel(scene)}'" }
                    scene.renderSettlingFrame(frame++ * FRAME_NANOS, 0, 1)
                }
                repeat(20) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, 20) }
                val today = heading(scene, "Today")
                if (today == null) failures += "@${scale}x: the day heading is not composed"
                else {
                    val bounds = today.boundsInRoot
                    if (bounds.top < -0.5f || bounds.bottom > surface.height + 0.5f || bounds.left < -0.5f || bounds.right > surface.width + 0.5f)
                        failures += "@${scale}x: the day heading is off screen at $bounds"
                }
                val shot = picture(scene, frame)
                val rect = rowBounds(shot)
                if (rect == null) failures += "@${scale}x: no focused row on screen"
                else {
                    checkFill(scene, shot, rect, scale)
                    if (today != null && today.boundsInRoot.bottom > rect.top + 1f)
                        failures += "@${scale}x: the day heading at ${today.boundsInRoot} is not above the first row at $rect"
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun comingBackToARowFurtherDownKeepsItAndItsWholeFill() {
        val failures = mutableListOf<String>()
        for (scale in listOf(1f, 1.3f, 2f)) {
            val surface = surface(scale)
            val entries = mutableStateOf(initialEntries())
            val visiting = mutableStateOf(true)
            var focusManager: FocusManager? = null
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    focusManager = LocalFocusManager.current
                    val routes = rememberSaveableStateHolder()
                    if (visiting.value) routes.SaveableStateProvider("history") {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            TvHistoryScreen(entries.value, busy = false, error = null, open = {}, clear = {})
                        }
                    }
                }
            }
            try {
                var frame = 0L
                fun frames(count: Int = 10) = repeat(count) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, count) }
                fun await(what: String, condition: () -> Boolean) {
                    val deadline = System.nanoTime() + 10_000_000_000L
                    while (!condition()) {
                        check(System.nanoTime() < deadline) { "@${scale}x: timed out waiting for $what, focus '${focusedLabel(scene)}'" }
                        frames(2)
                    }
                }
                await("the first row") { focusedLabel(scene).contains("Invented Title 01") }
                frames(20)
                repeat(5) {
                    val consumed = scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                    scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
                    frames(10)
                    if (!consumed) { focusManager?.moveFocus(FocusDirection.Down); frames(10) }
                }
                await("the sixth row") { focusedLabel(scene).contains("Invented Title 06") }
                val rowNode = nodes(scene).first { it.config.getOrNull(SemanticsProperties.Focused) == true }
                assertTrue(rowNode.config[SemanticsActions.OnClick].action?.invoke() == true, "@${scale}x: the focused row opens")
                frames(4)
                visiting.value = false
                frames(6)
                entries.value = listOf(row(9, "Today")) + entries.value
                visiting.value = true
                frames(4)
                await("the returned row") { focusedLabel(scene).contains("Invented Title 06") }
                frames(20)
                val shot = picture(scene, frame)
                val rect = rowBounds(shot)
                if (rect == null) failures += "@${scale}x: the returned row is not on screen"
                else {
                    checkFill(scene, shot, rect, scale)
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
