package org.viptv.app.player

import android.content.Intent
import android.os.Looper
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.ApplicationController
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@UnstableApi
class AndroidPictureInPictureTest {
    @Test fun extremeWideVideoClampsToThePlatformMaximum() {
        assertEquals(Rational(239, 100), clampPipAspectRatio(3000, 100))
    }

    @Test fun extremeTallVideoClampsToThePlatformMinimum() {
        assertEquals(Rational(100, 239), clampPipAspectRatio(100, 3000))
    }

    @Test fun zeroSizedVideoFallsBackToWidescreen() {
        assertEquals(Rational(16, 9), clampPipAspectRatio(0, 0))
    }

    @Test fun unknownSizedVideoFallsBackToWidescreen() {
        assertEquals(Rational(16, 9), clampPipAspectRatio(0, 1080))
        assertEquals(Rational(16, 9), clampPipAspectRatio(1920, -1))
    }

    @Test fun normalVideoKeepsItsAspectRatio() {
        assertEquals(Rational(16, 9), clampPipAspectRatio(1920, 1080))
    }

    @Test fun theWindowsNextActionPlaysTheOfferedEpisodeUntilItIsWithdrawn() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var plays = 0
        val offer = { plays++; Unit }
        fun pressNext() {
            activity.sendBroadcast(Intent("org.viptv.app.pictureinpicture.NEXT").setPackage(activity.packageName))
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            AndroidPictureInPicture.attach(activity, ApplicationController(scope, store), television = false)
            PictureInPictureWindow.offerNext(offer)
            pressNext()
            assertEquals(1, plays)
            PictureInPictureWindow.withdrawNext(offer)
            pressNext()
            assertEquals(1, plays, "No next episode, no action")
        } finally {
            PictureInPictureWindow.withdrawNext(offer)
            AndroidPictureInPicture.detach()
            scope.cancel()
        }
    }
}
