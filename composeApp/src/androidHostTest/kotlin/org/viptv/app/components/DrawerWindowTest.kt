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
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class DrawerWindowTest {
    private fun drawerWindow(): WindowManager.LayoutParams {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var drawer: View? = null
        activity.setContent {
            CompositionLocalProvider(LocalPhoneBars provides PhoneBars(0.dp, 0.dp, 48.dp)) {
                DrawerPopup({}) {
                    drawer = LocalView.current
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        return assertNotNull(drawer).rootView.layoutParams as WindowManager.LayoutParams
    }

    @Test @Config(sdk = [28]) fun aDrawerCoversTheNavigationBarBelowApi30() {
        val window = drawerWindow()
        assertEquals(MATCH_PARENT, window.width)
        assertEquals(MATCH_PARENT, window.height)
        assertTrue(window.flags and FLAG_LAYOUT_NO_LIMITS != 0)
    }

    @Test @Config(sdk = [36]) fun aDrawerIsUnclippedFromApi30() {
        assertTrue(drawerWindow().flags and FLAG_LAYOUT_NO_LIMITS != 0)
    }
}
