package org.viptv.app.player

import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@UnstableApi
class LongCallTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aCallOfHalfAnHourHoldsTheFilmAndItPlaysOn() {
        val film = folder.newFile("film.mkv").apply { writeBytes(film(Index.Listed)) }
        plays(Uri.fromFile(film).toString(), startMillis = 60_000) {
            val audio = shadowOf(RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java))
            session.play()
            idleUntil { player.isPlaying && audio.lastAudioFocusRequest != null }
            val focus = audio.lastAudioFocusRequest.listener
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            idleUntil { player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS }
            val held = player.currentPosition
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(30))
            assertFalse(player.isPlaying)
            assertEquals(held, player.currentPosition)
            assertTrue(facts.snapshot().none { it == PlayerFact.Stuck || it == PlayerFact.Failed }, "${facts.snapshot()}")
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            idleUntil { player.isPlaying }
        }
    }
}
