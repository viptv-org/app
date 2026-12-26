package org.viptv.app.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.viptv.app.awaitState
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.test.*

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Media3ProviderSubtitleTransitionTest {
    @Test fun offAndRemovalClearThePaintedLineWhileFailedAndPendingReplacementsLeaveItVisible() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val player = ExoPlayer.Builder(context).build()
        val view = PlayerView(context)
        val waiting = CompletableDeferred<ByteArray>()
        val bytes = "1\n00:00:01,000 --> 00:00:09,000\nA visible caption".encodeToByteArray()
        val candidates = listOf("good", "bad", "pending").map { SubtitleCandidate(it, "test", "en", it) }
        val input = PlaybackInput("test", "file:///test.mkv", providerSubtitles = candidates, subtitleContent = { id ->
            when (id) {
                "good" -> bytes
                "pending" -> waiting.await()
                else -> error("Subtitle failed to load")
            }
        })
        var failures = 0
        var selected: Int? = null
        val tracks = Media3Tracks(player, input) { fact ->
            if (fact is PlayerFact.Tracks) selected = fact.options.subtitles.firstOrNull { it.selected }?.id
        }
        val subtitles = Media3ProviderSubtitles(player, input, this, tracks, Media3CaptionStyle(captionLook(input.preferences)), { 2_000 }) { _, _ -> failures++ }
        try {
            subtitles.bind(view)
            val overlay = requireNotNull(view.overlayFrameLayout)
            val layer = (0 until overlay.childCount).map(overlay::getChildAt).filterIsInstance<SubtitleView>().single()
            fun painted(): Boolean {
                val width = 800
                val height = 400
                layer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layer.layout(0, 0, width, height)
                return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).let { image ->
                    layer.draw(Canvas(image))
                    val pixels = IntArray(width * height)
                    image.getPixels(pixels, 0, width, 0, 0, width, height)
                    image.recycle()
                    pixels.any { it ushr 24 != 0 }
                }
            }
            val good = input.providerTrackId("good")
            subtitles.select(good)
            awaitState { selected == good }
            assertTrue(painted())
            subtitles.select(input.providerTrackId("bad"))
            awaitState { failures == 1 }
            assertEquals(good, selected)
            assertTrue(painted())
            subtitles.select(input.providerTrackId("pending"))
            assertTrue(painted())
            subtitles.select(null)
            waiting.complete(bytes)
            assertFalse(painted(), "Off clears the old provider line before a late load can complete")
            assertNull(selected)
            subtitles.select(good)
            awaitState { selected == good }
            assertTrue(painted())
            input.updateProviderSubtitles(emptyList())
            subtitles.sourcesChanged(emptyList())
            assertFalse(painted(), "Removing the selected provider track clears its line")
            assertNull(selected)
        } finally { subtitles.close(); player.release() }
    }
}
