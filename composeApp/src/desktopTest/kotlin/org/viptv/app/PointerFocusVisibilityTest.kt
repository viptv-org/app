package org.viptv.app

import org.viptv.app.components.FocusLiftScale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.SideNavigation
import org.viptv.app.components.pointerClickable
import org.viptv.app.features.details.DesktopDetailHero
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PointerFocusVisibilityTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Harness(val scene: ImageComposeScene) : AutoCloseable {
        var timeNs = 0L
        private fun millis() = timeNs / 1_000_000L

        fun advance(frames: Int = 10): Bitmap {
            repeat(frames - 1) {
                scene.render(timeNs).close()
                timeNs += 16_666_667L
            }
            val bitmap = scene.render(timeNs).use { Bitmap.makeFromImage(it) }
            timeNs += 16_666_667L
            return bitmap
        }

        fun pressAndHold(at: Offset, holdMs: Long = 350L): Bitmap {
            scene.sendPointerEvent(
                PointerEventType.Press, at,
                type = PointerType.Mouse,
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
                timeMillis = millis(),
            )
            val steps = ((holdMs / 16L).toInt()).coerceAtLeast(2)
            return advance(steps)
        }

        fun release(at: Offset) {
            scene.sendPointerEvent(
                PointerEventType.Release, at,
                type = PointerType.Mouse,
                button = PointerButton.Primary,
                timeMillis = millis(),
            )
        }

        fun move(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Move, at, type = PointerType.Mouse, timeMillis = millis())
        }

        fun key(key: Key): Bitmap {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            return advance(12)
        }

        fun nodes(): List<SemanticsNode> =
            scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

        fun textOf(node: SemanticsNode): String =
            (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")

        fun clickable(label: String): SemanticsNode =
            nodes().first { it.config.contains(SemanticsActions.OnClick) && textOf(it).contains(label) }

        override fun close() = scene.close()
    }

    private fun luminance(argb: Int): Int =
        ((argb shr 16 and 0xFF) + (argb shr 8 and 0xFF) + (argb and 0xFF)) / 3

    private fun maxEdgeLuminance(bitmap: Bitmap, b: Rect): Int {
        val cx = b.center.x.toInt()
        val cy = b.center.y.toInt()
        return maxOf(
            luminance(bitmap.getColor(cx, b.top.toInt() + 1)),
            luminance(bitmap.getColor(cx, b.bottom.toInt() - 1)),
            luminance(bitmap.getColor(b.left.toInt() + 1, cy)),
            luminance(bitmap.getColor(b.right.toInt() - 1, cy)),
        )
    }

    // A focused card lifts, so its ring sits on the scaled art's edge.
    private fun Rect.lifted() = Rect(center.x - width * FocusLiftScale / 2, center.y - height * FocusLiftScale / 2,
        center.x + width * FocusLiftScale / 2, center.y + height * FocusLiftScale / 2)

    private fun minEdgeLuminance(bitmap: Bitmap, b: Rect): Int {
        val cx = b.center.x.toInt()
        val cy = b.center.y.toInt()
        return minOf(
            luminance(bitmap.getColor(cx, b.top.toInt() + 1)),
            luminance(bitmap.getColor(cx, b.bottom.toInt() - 1)),
            luminance(bitmap.getColor(b.left.toInt() + 1, cy)),
            luminance(bitmap.getColor(b.right.toInt() - 1, cy)),
        )
    }

    @Test fun sideNavigationPointerHoldHidesRingUntilKeyboardNavigation() {
        val scene = ImageComposeScene(200, 700, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    SideNavigation(Screen.Home) {}
                }
            }
        }
        Harness(scene).use { h ->
            h.advance(15)
            val movies = h.clickable("Movies")
            val moviesBounds = movies.boundsInRoot

            val held = h.pressAndHold(moviesBounds.center, holdMs = 350L)
            assertTrue(
                maxEdgeLuminance(held, moviesBounds) < 120,
                "pointer press and hold on Movies must not draw a white focus ring (max=${maxEdgeLuminance(held, moviesBounds)})",
            )

            h.release(moviesBounds.center)
            h.move(Offset(190f, 690f))
            val afterRelease = h.advance(12)
            assertTrue(
                maxEdgeLuminance(afterRelease, moviesBounds) < 120,
                "releasing pointer on Movies must not leave a white focus ring (max=${maxEdgeLuminance(afterRelease, moviesBounds)})",
            )

            val afterKey = h.key(Key.DirectionDown)
            val focusedNode = h.nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
                ?: h.clickable("Series")
            assertTrue(
                minEdgeLuminance(afterKey, focusedNode.boundsInRoot) > 200,
                "keyboard navigation must draw the white focus ring on ${h.textOf(focusedNode)} (min=${minEdgeLuminance(afterKey, focusedNode.boundsInRoot)})",
            )

            val afterSecondPress = h.pressAndHold(focusedNode.boundsInRoot.center, holdMs = 50L)
            assertTrue(
                maxEdgeLuminance(afterSecondPress, focusedNode.boundsInRoot) < 120,
                "subsequent pointer press must hide the focus ring immediately (max=${maxEdgeLuminance(afterSecondPress, focusedNode.boundsInRoot)})",
            )
            h.release(focusedNode.boundsInRoot.center)
        }
    }

    @Test fun desktopDetailHeroPointerHoldHidesRingUntilKeyboardNavigation() {
        val card = PreviewData.hero.copy(landscape = null, poster = null, logo = null)
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    DesktopDetailHero(card, play = {}, save = {}, saved = false)
                }
            }
        }
        Harness(scene).use { h ->
            h.advance(15)
            val play = h.clickable("Play")
            val playBounds = play.boundsInRoot
            val playHeld = h.pressAndHold(playBounds.center, holdMs = 350L)
            val playHeldInnerMin = (playBounds.top.toInt() + 1..playBounds.top.toInt() + 6).minOf { y ->
                luminance(playHeld.getColor(playBounds.center.x.toInt(), y))
            }
            assertTrue(
                playHeldInnerMin > 210,
                "pointer hold on white Play button must not draw the dark focus gap (min=$playHeldInnerMin)",
            )
            h.release(playBounds.center)

            val source = h.clickable(CHOOSE_SOURCE_LABEL)
            val sourceBounds = source.boundsInRoot

            val held = h.pressAndHold(sourceBounds.center, holdMs = 350L)
            assertTrue(
                maxEdgeLuminance(held, sourceBounds) < 120,
                "pointer hold on detail hero Choose source must not draw a focus ring (max=${maxEdgeLuminance(held, sourceBounds)})",
            )
            h.release(sourceBounds.center)

            val afterTab = h.key(Key.Tab)
            val focusedNode = h.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }
            val fb = focusedNode.boundsInRoot
            val isWhiteButton = luminance(afterTab.getColor(fb.center.x.toInt(), fb.center.y.toInt())) > 200
            if (isWhiteButton) {
                val darkGapLuminance = (fb.top.toInt() + 1..fb.top.toInt() + 6).minOf { y ->
                    luminance(afterTab.getColor(fb.center.x.toInt(), y))
                }
                assertTrue(
                    darkGapLuminance < 180,
                    "keyboard focus on white Play button must draw the dark inner gap (min=$darkGapLuminance)",
                )
            } else {
                assertTrue(
                    minEdgeLuminance(afterTab, fb) > 200,
                    "keyboard focus on ${h.textOf(focusedNode)} must draw the white focus ring",
                )
            }
        }
    }

    @Test fun searchFilterPillPointerHoldHidesRingUntilKeyboardNavigation() {
        val scene = ImageComposeScene(1024, 600, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    SearchScreen(
                        term = "dune", results = emptyList(), addons = emptyList(), busy = false, error = null,
                        desktop = true, query = {}, open = {}, editQuery = {},
                    )
                }
            }
        }
        Harness(scene).use { h ->
            h.advance(15)
            val moviesTab = h.nodes().first { it.config.contains(SemanticsActions.OnClick) && h.textOf(it) == "Movies" }
            val b = moviesTab.boundsInRoot

            val held = h.pressAndHold(b.center, holdMs = 350L)
            assertTrue(
                maxEdgeLuminance(held, b) < 120,
                "pointer hold on Search Movies pill must not draw a white focus ring (max=${maxEdgeLuminance(held, b)})",
            )
            h.release(b.center)

            val afterKey = h.key(Key.Tab)
            val focused = h.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertTrue(
                minEdgeLuminance(afterKey, focused.boundsInRoot) > 200,
                "Tab on Search filter pills must draw the focus ring on ${h.textOf(focused)}",
            )
        }
    }

    @Test fun mediaCardPointerClickHidesFocusOutlineUntilKeyboardNavigation() {
        val card = PreviewData.hero.copy(landscape = null, poster = null, logo = null)
        val scene = ImageComposeScene(600, 500, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background).padding(40.dp)) {
                    MediaCard(card, width = 240, open = {})
                }
            }
        }
        Harness(scene).use { h ->
            h.advance(15)
            val node = h.clickable(card.title)
            val artRect = Rect(node.boundsInRoot.left, node.boundsInRoot.top, node.boundsInRoot.right, node.boundsInRoot.top + 135f)

            h.pressAndHold(artRect.center, holdMs = 350L)
            h.release(artRect.center)
            h.move(Offset(580f, 480f))
            val afterClick = h.advance(15)
            assertTrue(
                maxEdgeLuminance(afterClick, artRect) < 120,
                "MediaCard must not show a stuck focus outline after pointer click (max=${maxEdgeLuminance(afterClick, artRect)})",
            )

            val afterKey = h.key(Key.Tab)
            assertTrue(
                minEdgeLuminance(afterKey, artRect.lifted()) > 200,
                "keyboard navigation must reveal MediaCard's FocusOutline (min=${minEdgeLuminance(afterKey, artRect.lifted())})",
            )

            h.pressAndHold(artRect.center, holdMs = 50L)
            h.release(artRect.center)
            h.move(Offset(580f, 480f))
            val afterSecondClick = h.advance(15)
            assertTrue(
                maxEdgeLuminance(afterSecondClick, artRect) < 120,
                "subsequent pointer press must clear MediaCard's FocusOutline (max=${maxEdgeLuminance(afterSecondClick, artRect)})",
            )
        }
    }

    @Test fun shapedHighlightHidesFocusLayerOnPointerPressAndShowsOnKeyboard() {
        val pill = RoundedCornerShape(24.dp)
        val scene = ImageComposeScene(240, 120, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    Box(
                        Modifier.offset(40.dp, 36.dp).size(160.dp, 48.dp)
                            .background(Palette.surface, pill)
                            .pointerClickable(shape = pill, onClickLabel = "Pill") {},
                    )
                }
            }
        }
        Harness(scene).use { h ->
            val rest = h.advance(10)
            val center = Offset(120f, 60f)
            val restColor = rest.getColor(120, 60)

            h.pressAndHold(center, holdMs = 350L)
            h.release(center)
            h.move(Offset(5f, 5f))
            val afterClick = h.advance(15)
            val pillNode = h.nodes().first { it.config.contains(SemanticsActions.OnClick) }
            assertEquals(true, pillNode.config.getOrNull(SemanticsProperties.Focused), "pointer click focuses the pill")
            assertEquals(restColor, afterClick.getColor(120, 60), "pointer click must not leave ShapedHighlight focus layer stuck")

            val afterKey = h.key(Key.Tab)
            assertNotEquals(restColor, afterKey.getColor(120, 60), "keyboard navigation must show ShapedHighlight focus layer")

            h.pressAndHold(center, holdMs = 50L)
            h.release(center)
            h.move(Offset(5f, 5f))
            val afterSecondClick = h.advance(15)
            assertEquals(restColor, afterSecondClick.getColor(120, 60), "subsequent pointer press clears ShapedHighlight focus layer")
        }
    }

    @Test fun desktopTitleBarSearchInputKeepsFocusBorderOnPointerClickWhileChromeButtonsHideIt() {
        val scene = ImageComposeScene(1280, 100, Density(1f)) {
            ViptvTheme(pointer = true) {
                DesktopTitleBar(
                    ApplicationState(screen = Screen.Home), mac = false,
                    navigate = {}, search = {}, menu = {}, minimize = {}, maximize = {}, close = {}, Modifier,
                    back = {},
                )
            }
        }
        Harness(scene).use { h ->
            h.advance(15)
            val back = h.clickable("Back")
            val heldBack = h.pressAndHold(back.boundsInRoot.center, holdMs = 350L)
            assertTrue(
                maxEdgeLuminance(heldBack, back.boundsInRoot) < 120,
                "pointer hold on Back chrome button must not draw a white focus ring (max=${maxEdgeLuminance(heldBack, back.boundsInRoot)})",
            )
            h.release(back.boundsInRoot.center)

            val searchField = h.nodes().first { it.config.contains(SemanticsProperties.EditableText) }
            h.pressAndHold(searchField.boundsInRoot.center, holdMs = 100L)
            h.release(searchField.boundsInRoot.center)
            val afterSearchClick = h.advance(12)
            val searchTopEdge = (searchField.boundsInRoot.top.toInt() - 12).coerceAtLeast(0)..searchField.boundsInRoot.top.toInt()
            val maxSearchBorder = searchTopEdge.maxOf { y -> luminance(afterSearchClick.getColor(searchField.boundsInRoot.center.x.toInt(), y)) }
            assertTrue(maxSearchBorder > 200, "clicking the search text field must still show its focus outline (max=$maxSearchBorder)")
        }
    }

    @Test fun televisionModeAlwaysDrawsFocusRingsEvenAfterPointerPress() {
        val card = PreviewData.hero.copy(landscape = null, poster = null, logo = null)
        val scene = ImageComposeScene(600, 500, Density(1f)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background).padding(40.dp)) {
                    MediaCard(card, width = 240, open = {})
                }
            }
        }
        Harness(scene).use { h ->
            h.advance(15)
            val node = h.clickable(card.title)
            val artRect = Rect(node.boundsInRoot.left, node.boundsInRoot.top, node.boundsInRoot.right, node.boundsInRoot.top + 135f)
            h.pressAndHold(artRect.center, holdMs = 100L)
            h.release(artRect.center)
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "TV card takes focus")
            val after = h.advance(15)
            assertTrue(
                minEdgeLuminance(after, artRect.lifted()) > 200,
                "TV mode must always keep focus rings visible (min=${minEdgeLuminance(after, artRect.lifted())})",
            )
        }
    }
}
