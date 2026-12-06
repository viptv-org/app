package org.viptv.app.cast

import androidx.activity.ComponentActivity
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AndroidCastSenderTest {
    @Test fun aDeviceWithoutPlayServicesNeverShowsTheCastButton() {
        AndroidCast.attach(RuntimeEnvironment.getApplication(), "org.viptv.experiment.MainActivity")
        assertSame(NoCastSender, platformCastSender("ABCDEF12"))
    }

    @Test fun theDevicePickerOpensOverTheAppsMaterialActivity() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        val selector = MediaRouteSelector.Builder().addControlCategory(MediaControlIntent.CATEGORY_REMOTE_PLAYBACK).build()
        val chooser = assertNotNull(castDialog(activity, selector, connected = false))
        chooser.show()
        assertTrue(chooser.isShowing)
        chooser.dismiss()
        val controller = assertNotNull(castDialog(activity, selector, connected = true))
        controller.show()
        assertTrue(controller.isShowing)
        controller.dismiss()
        assertNull(castDialog(activity, null, connected = false))
    }
}
