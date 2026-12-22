package org.viptv.app.components

import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.MATCH_PARENT
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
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
import kotlin.test.assertTrue

private val FRAME = Duration.ofMillis(16)
private const val FRAMES = 10

@RunWith(RobolectricTestRunner::class)
class DrawerWindowTest {
    private fun checkDrawerWindow(check: (WindowManager.LayoutParams) -> Unit) {
        // An open popup asks for a frame forever: unpaused, idle() never catches up and the traces fill the heap.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME)
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            var drawer: View? = null
            controller.setup().get().setContent {
                CompositionLocalProvider(LocalPhoneBars provides PhoneBars(0.dp, 0.dp, 48.dp)) {
                    DrawerPopup({}) {
                        drawer = LocalView.current
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
            repeat(FRAMES) { shadowOf(Looper.getMainLooper()).idleFor(FRAME) }
            check(assertNotNull(drawer).rootView.layoutParams as WindowManager.LayoutParams)
        }
    }

    @Test @Config(sdk = [28]) fun aDrawerCoversTheNavigationBarBelowApi30() = checkDrawerWindow { window ->
        assertEquals(MATCH_PARENT, window.width)
        assertEquals(MATCH_PARENT, window.height)
        assertTrue(window.flags and FLAG_LAYOUT_NO_LIMITS != 0)
    }

    @Test @Config(sdk = [36]) fun aDrawerIsUnclippedFromApi30() = checkDrawerWindow { window ->
        assertTrue(window.flags and FLAG_LAYOUT_NO_LIMITS != 0)
    }
}
