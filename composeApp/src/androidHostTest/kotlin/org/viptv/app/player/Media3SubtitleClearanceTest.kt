package org.viptv.app.player

import android.view.View
import android.view.ViewGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.viptv.app.connection.ProfilePreferences
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Media3SubtitleClearanceTest {
    private fun layers(view: View): List<SubtitleView> = when (view) {
        is SubtitleView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { layers(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun visibleControlsLiftEverySubtitleLayerAboveThemAndHidingThemDropsTheLift() {
        val context = RuntimeEnvironment.getApplication()
        val player = ExoPlayer.Builder(context).build()
        val scope = CoroutineScope(Dispatchers.Main)
        val input = PlaybackInput("clearance", "file:///none")
        val tracks = Media3Tracks(player, input) { }
        val subtitles = Media3ProviderSubtitles(player, input, scope, tracks, Media3CaptionStyle(captionLook(ProfilePreferences())), { 0L }) { _, _ -> }
        val view = PlayerView(context)
        try {
            view.player = player
            subtitles.bind(view)
            view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1920, 1080)
            val drawn = layers(view).filter { it.visibility != View.INVISIBLE }
            assertEquals(2, drawn.size, "the embedded and sidecar layers")
            subtitles.clearance(846)
            assertTrue(drawn.all { it.paddingBottom == 1080 - 846 }, drawn.map { it.paddingBottom }.toString())
            subtitles.clearance(null)
            assertTrue(drawn.all { it.paddingBottom == 0 })
        } finally { subtitles.close(); scope.cancel(); player.release() }
    }
}
