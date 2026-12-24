@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.components.back
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(600)
class TvCornerCardsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun bothCardsFit(update: Rect, crash: Rect) {
        assertTrue(update.right == crash.right, "same right edge: $update, $crash")
        assertTrue(crash.top > update.bottom, "the crash card sits below the update card: $update, $crash")
        listOf(update, crash).forEach { card ->
            assertTrue(card.left >= 96f - .5f && card.top >= 96f - .5f, "inside the top-left edge: $card")
            assertTrue(card.right <= 1920f - 96f + .5f && card.bottom <= 1080f - 96f + .5f, "inside the page edges: $card")
        }
    }

    private fun updateFirst(textScale: Float) {
        TvCornerScene(deterministicImages, textScale).use { scene ->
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
        TvCornerScene(deterministicImages, textScale).use { scene ->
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
        TvCornerScene(deterministicImages, 1f).use { scene ->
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
        TvCornerScene(deterministicImages, 1f).use { scene ->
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

    @Test fun theLowerCardWaitsWhileTheUpperCardLeavesItNoRoom() {
        TvCornerScene(deterministicImages, 3f).use { scene ->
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
        TvCornerScene(deterministicImages, 1f).use { scene ->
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
        TvCornerScene(deterministicImages, 1f).use { scene ->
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
            TvCornerScene(deterministicImages, scale).use { scene ->
                scene.open()
                scene.focus("Movies")
                scene.crash(true)
                scene.update()
                scene.until("both cards") { scene.bounds("app-update-prompt") != null && scene.bounds("crash-report-prompt") != null }
                scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
                scene.frames(30)
                scene.capture("both-$name")
            }
            TvCornerScene(deterministicImages, scale).use { scene ->
                scene.open()
                scene.focus("Movies")
                scene.update()
                scene.until("the update card to take focus") { scene.focusedLabel().contains("Update") }
                scene.frames(30)
                scene.capture("update-alone-$name")
            }
            TvCornerScene(deterministicImages, scale).use { scene ->
                scene.open()
                scene.crash(true)
                scene.until("the crash card") { scene.bounds("crash-report-prompt") != null }
                scene.press(Key.DirectionUp)
                assertEquals("crash-report-send", scene.focusedTag())
                scene.frames(30)
                scene.capture("crash-alone-$name")
            }
        }
    }
}
