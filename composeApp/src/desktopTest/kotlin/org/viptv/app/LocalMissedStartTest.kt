package org.viptv.app

import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Freshness
import org.viptv.app.state.Screen
import org.viptv.app.state.closePlayer
import org.viptv.app.state.observePlayback
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.app.state.savePosition
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SubtitleSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class LocalMissedStartTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "library", title = "Example Film", badges = emptyList())
    private val source = SourceCandidate("source", "addon:source", "Source")
    private val length = 6_720_000L
    private val saved = 842_000L

    private inner class Device(private val fixture: LocalSetupFixture) {
        val writes = EngineRequests<Long>()
        private val local = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int) = DetailSnapshot(movie, episodes = emptyList())
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit) = SourcesOutcome(listOf(source)).also(publish)
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext) =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            override suspend fun openSource(id: String) = PlaybackInput(id, "https://media.example/$id", positionMillis = saved, profileId = "default")
            override suspend fun subtitles(profile: String, card: Card) =
                SubtitleSnapshot(Scope("", "", "", 0), emptyList(), emptyList(), complete = true)
            override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) { writes += positionMillis }
        }
        val controller = fixture.controller(freshness = Freshness(fixture.clock.timeSource)) { local }.also {
            it.local = local
            it.capability = { DeviceCapability() }
            it.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()), preferences = PreferencesSnapshot(preferences = ProfilePreferences()))
        }
        val state get() = controller.state.value

        fun opens() {
            fixture.clock.act { controller.playTitle(movie) }
            fixture.clock.until("the source list") { state.screen == Screen.Sources && state.sources.isNotEmpty() }
            fixture.clock.act { controller.playSource(source) }
            fixture.clock.until("the player") { state.playback != null }
            assertEquals(saved, state.playback!!.positionMillis)
        }

        fun plays(vararg positions: Long) = positions.forEach { fixture.clock.act { controller.observePlayback(PlayerFact.Progress(it, length)) } }

        fun watchesTo(position: Long) {
            fixture.clock.pass(20.seconds)
            plays(position, position + 500)
            fixture.clock.act { controller.savePosition() }
        }

        fun leaves() {
            fixture.clock.act { controller.closePlayer() }
            fixture.clock.pass(1.seconds)
            assertNull(state.playback)
        }
    }

    private fun device(test: Device.() -> Unit) {
        val fixture = LocalSetupFixture()
        val device = Device(fixture)
        try { device.test() } finally { fixture.close(device.controller) }
    }

    @Test fun watchingOnFromTheBeginningKeepsThePlaceWithoutAnAccount() = device {
        opens()
        plays(saved, 0, 500, 1_000)
        assertEquals("Couldn't continue from 14:02. Playing from the beginning.", state.playerNotice?.text)
        listOf(60_000L, 300_000L, 600_000L, 810_000L).forEach(::watchesTo)
        leaves()
        assertEquals(emptyList(), writes.snapshot())
    }

    @Test fun theViewersSkipAfterAMissedStartSavesWithoutAnAccount() = device {
        opens()
        plays(saved, 0, 500, 1_000)
        TvPlayerState(state.playback, listOf(PlayerFact.Progress(1_000, length)), TvPlayerScene.Controls).send(PlayerCommand.Seek(1_200_000), null)
        plays(1_200_000, 1_200_500)
        leaves()
        assertEquals(listOf(1_200_500L), writes.snapshot())
    }
}
