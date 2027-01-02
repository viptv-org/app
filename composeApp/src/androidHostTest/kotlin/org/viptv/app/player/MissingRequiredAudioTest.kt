package org.viptv.app.player

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.RuntimeEnvironment

@UnstableApi
class MissingRequiredAudioTest : SeekingTest() {
    @get:Rule val folder = TemporaryFolder()

    @Test fun theStopIsNotReportedAsTheViewersPause() {
        val file = folder.newFile("film.mkv").apply { writeBytes(film(Index.Listed)) }
        val scope = CoroutineScope(Dispatchers.Main)
        val input = PlaybackInput("media", file.toURI().toString(), requiredAudioIndex = 5)
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it }
        try {
            session.open(paused = false)
            Playing(input, session, scope).run {
                idleUntil { failures().isNotEmpty() && player.playbackState == Player.STATE_READY }
                assertEquals(false, player.playWhenReady)
            }
            assertEquals(emptyList(), facts.snapshot().filterIsInstance<PlayerFact.PauseChanged>())
        } finally { session.close(); scope.cancel() }
    }
}
