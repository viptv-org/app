package org.viptv.app.components

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private val FRAME = Duration.ofMillis(16)
private const val FRAMES = 10

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36])
class PopupBackTest {
    private class Opened(val window: View, val closes: () -> Int) {
        fun touch(action: Int, x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            window.dispatchTouchEvent(event)
            event.recycle()
            frames()
        }
        fun back() {
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            frames()
        }
    }

    private fun open(popup: @Composable (close: () -> Unit, content: @Composable () -> Unit) -> Unit, check: Opened.() -> Unit) {
        // An open popup asks for a frame forever: unpaused, idle() never catches up and the traces fill the heap.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME)
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            var window: View? = null
            var closes = 0
            var shown by mutableStateOf(true)
            controller.setup().get().setContent {
                if (shown) popup({ closes++; shown = false }) {
                    window = LocalView.current
                    Box(Modifier.size(120.dp))
                }
            }
            frames()
            Opened(assertNotNull(window).rootView) { closes }.check()
        }
    }

    @Test fun aBackSwipeOverAPopupLeavesTheClosingToBack() = open({ close, content -> InputPopup(close, content = content) }) {
        touch(MotionEvent.ACTION_DOWN, -20f, 40f)
        touch(MotionEvent.ACTION_CANCEL, -20f, 40f)
        assertEquals(0, closes(), "the swipe's first touch must not close the popup")
        back()
        assertEquals(1, closes())
    }

    @Test fun aTapOutsideAPopupStillClosesIt() = open({ close, content -> InputPopup(close, content = content) }) {
        touch(MotionEvent.ACTION_DOWN, -20f, 40f)
        touch(MotionEvent.ACTION_UP, -20f, 40f)
        assertEquals(1, closes())
    }

    @Test fun aTapInsideAPopupKeepsIt() = open({ close, content -> InputPopup(close, content = content) }) {
        touch(MotionEvent.ACTION_DOWN, 20f, 20f)
        touch(MotionEvent.ACTION_UP, 20f, 20f)
        assertEquals(0, closes())
    }

    @Test fun backClosesADrawerNothingFocused() = open({ close, content ->
        CompositionLocalProvider(LocalPhoneBars provides PhoneBars(0.dp, 0.dp, 48.dp)) { DrawerPopup(close, content) }
    }) {
        window.clearFocus()
        back()
        assertEquals(1, closes())
    }
}

private fun frames() = repeat(FRAMES) { shadowOf(Looper.getMainLooper()).idleFor(FRAME) }
