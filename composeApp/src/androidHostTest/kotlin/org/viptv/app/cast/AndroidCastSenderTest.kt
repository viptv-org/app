package org.viptv.app.cast

import androidx.activity.ComponentActivity
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import com.google.android.gms.cast.MediaStatus
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.assertEquals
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

    @Test fun aTvWithNothingToPlayHasNoPlace() {
        for (state in listOf(MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.PLAYER_STATE_BUFFERING))
            assertEquals(0, playingPosition(state, 0))
        for (state in listOf(null, MediaStatus.PLAYER_STATE_UNKNOWN, MediaStatus.PLAYER_STATE_IDLE, MediaStatus.PLAYER_STATE_LOADING))
            assertNull(playingPosition(state, 0))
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
