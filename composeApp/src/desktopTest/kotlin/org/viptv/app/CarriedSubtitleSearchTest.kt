package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.app.features.player.RestoreTrackChoices
import org.viptv.app.features.player.carriedSubtitleSearchMillis
import org.viptv.app.player.*
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class CarriedSubtitleSearchTest {
    @get:Rule val uiThread = UiThreadRule()
    private val rule = ProfilePreferences(preferred_subtitle_language = "en", subtitle_mode = "always")
    private val english = PlaybackTrack(0, "English", false, "en")
    private val harbor = SubtitleCandidate("harbor", "addon:harbor", "es", "Spanish · Harbor")

    private inner class Player(pick: SubtitlePick) {
        val input = PlaybackInput("two", "file:///two.mkv", preferences = rule).also {
            it.subtitlePicks = SubtitlePicks { null }.apply { play("series"); choose(pick) }
            it.reportProviderDiscovery(ProviderSubtitleDiscovery.Finding)
            it.carrySubtitlePick()
        }
        var tracks by mutableStateOf(PlaybackTracks(subtitles = listOf(english)))
        var ready by mutableStateOf(false)
        val asked = mutableListOf<PlayerCommand.SelectTrack>()
        private val scene = ImageComposeScene(8, 8, Density(1f)) { RestoreTrackChoices(input, tracks, ready) { asked += it } }
        private var now = 0L
        val mode get() = input.automaticSubtitles.value.subtitleMode

        fun run(millis: Long) { repeat((millis / 100).toInt() + 2) { scene.render(now).close(); now += 100_000_000L } }
        fun close() = scene.close()
    }

    private fun playing(pick: SubtitlePick, story: Player.() -> Unit) { val player = Player(pick); try { player.story() } finally { player.close() } }

    @Test fun theSearchEndsAfterAWhileAndALateAnswerStillCounts() = playing(SubtitlePick.Track("es", false, "addon:harbor", harbor.label)) {
        run(carriedSubtitleSearchMillis)
        assertEquals("never", mode, "the search ended before the player was ready")
        ready = true
        run(carriedSubtitleSearchMillis - 1_000)
        assertEquals("never", mode)
        run(1_000)
        assertEquals("always", mode)
        assertEquals(emptyList(), asked)
        input.updateProviderSubtitles(listOf(harbor))
        tracks = PlaybackTracks(subtitles = listOf(english) + input.providerTracks(null))
        run(100)
        assertEquals(listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, input.providerTrackId(harbor.id))), asked)
    }

    @Test fun offIsNotASearch() = playing(SubtitlePick.Off) {
        ready = true
        run(2 * carriedSubtitleSearchMillis)
        assertEquals("never", mode)
        assertEquals(listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null)), asked)
    }

    @Test fun aPickOfTheViewerInThisEpisodeEndsTheSearch() = playing(SubtitlePick.Track("es", false, null, "Spanish")) {
        ready = true
        run(100)
        input.reportTimingTracks(tracks)
        input.viewerChoseTrack(PlaybackTrackKind.Subtitle, english.id)
        input.updateProviderSubtitles(listOf(harbor))
        tracks = PlaybackTracks(subtitles = listOf(english) + input.providerTracks(null))
        run(100)
        assertEquals(emptyList(), asked)
    }
}
