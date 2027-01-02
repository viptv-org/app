package org.viptv.app

import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.app.state.saveProgress
import org.viptv.app.updates.DesktopExitHost
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SubtitleSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopExitRecoveryTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "library", title = "Example Film", badges = emptyList())
    private val row = SourceCandidate("first", "addon:first", "Source first")

    private inner class Harness {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val progress = RecordedList<Pair<String, Long>>()
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int) = DetailSnapshot(card, episodes = emptyList())
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                publish(SourcesOutcome(listOf(row)))
                return SourcesOutcome(listOf(row))
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            override suspend fun openSource(id: String) = PlaybackInput(id, "https://media.example/$id", profileId = "default")
            override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
                progress += card.identity.id to positionMillis
            }
            override suspend fun subtitles(profile: String, card: Card) =
                SubtitleSnapshot(Scope("", "", "", 0), emptyList(), emptyList(), complete = true)
        }
        val controller = fixture.controller { device }.also {
            it.local = device
            it.capability = { DeviceCapability() }
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "default", localMode = true,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences()))
        }
        fun close() = fixture.close(controller)
    }

    private fun Harness.openAndPlay(positionMillis: Long): PlaybackInput {
        clock.act { controller.playTitle(movie) }
        clock.until(what = "the sources are listed") { controller.state.value.sources.any { it.id == "first" } }
        clock.act { controller.playSource(controller.state.value.sources.first { it.id == "first" }) }
        clock.until(what = "playback starts") { controller.state.value.playback != null && controller.state.value.screen == Screen.Player }
        val input = assertNotNull(controller.state.value.playback)
        clock.act { controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, 600_000)) }
        val saved = clock.act { controller.saveProgress(false, final = true) }
        clock.until(what = "progress is saved") { saved?.isCompleted == true }
        return input
    }

    @Test fun afterPrepareToExitTheNextTitlePlaysAndSavesProgress() {
        val harness = Harness()
        try {
            val first = harness.openAndPlay(60_000)
            assertEquals(listOf("movie" to 60_000L), harness.progress.toList())
            harness.clock.act { DesktopExitHost({ listOf(harness.controller) }) {}.prepareToExit() }

            val second = harness.openAndPlay(120_000)
            assertTrue(second !== first)
            assertNotNull(harness.controller.state.value.playback)
            assertEquals(listOf("movie" to 60_000L, "movie" to 120_000L), harness.progress.toList())
        } finally {
            harness.close()
        }
    }
}
