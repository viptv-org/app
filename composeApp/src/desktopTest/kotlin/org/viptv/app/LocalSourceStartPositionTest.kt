package org.viptv.app

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.viptv.app.state.SourceMemoryBook
import org.viptv.app.state.SourceMemoryStore
import org.viptv.app.state.chooseAnotherSource
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.pickPlayerSource
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.app.state.playTitleFromStart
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

class LocalSourceStartPositionTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "library", title = "Example Film", badges = emptyList())
    private fun row(id: String) = SourceCandidate(id, "addon:$id", "Source $id")
    private val savedPosition = 300_000L

    private class MemoryStore : SourceMemoryStore {
        private var raw: String? = null
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private inner class Harness {
        val fixture = LocalSetupFixture()
        private val rows = listOf(row("first"), row("second"))
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot =
                DetailSnapshot(movie, episodes = emptyList())
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                publish(SourcesOutcome(rows))
                return SourcesOutcome(rows)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            override suspend fun openSource(id: String): PlaybackInput =
                PlaybackInput(id, "https://media.example/$id", positionMillis = savedPosition, profileId = "default")
            override suspend fun subtitles(profile: String, card: Card): SubtitleSnapshot =
                SubtitleSnapshot(Scope("", "", "", 0), emptyList(), emptyList(), complete = true)
            override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { controller ->
            controller.local = device
            controller.sourceMemory = SourceMemoryBook(MemoryStore())
            controller.capability = { DeviceCapability() }
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "default",
                localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences()),
            )
        }

        suspend fun settle() = withTimeout(WAIT_TIMEOUT) {
            while (true) {
                controller.sourceDetailJob?.join()
                controller.progressJob?.join()
                val job = controller.job ?: return@withTimeout
                job.join()
                if (controller.job === job && controller.sourceDetailJob?.isActive != true && controller.progressJob?.isActive != true) return@withTimeout
            }
        }

        fun close() = fixture.close(controller)
    }

    @Test fun playFromStartOnALocalProfileStartsAtZero() = runBlocking<Unit> {
        val h = Harness()
        try {
            h.controller.playTitleFromStart(movie)
            h.settle()
            assertEquals(Screen.Sources, h.controller.state.value.screen)
            assertEquals(listOf("first", "second"), h.controller.state.value.sources.map { it.id })
            h.controller.playSource(h.controller.state.value.sources.first { it.id == "first" })
            h.settle()
            val input = assertNotNull(h.controller.state.value.playback)
            assertEquals(Screen.Player, h.controller.state.value.screen)
            assertEquals(0L, input.positionMillis)
            assertTrue(input.startChosen)
        } finally { h.close() }
    }

    @Test fun changingTheSourceMidPlayKeepsThePositionOnALocalProfile() = runBlocking<Unit> {
        val h = Harness()
        try {
            h.controller.playTitle(movie)
            h.settle()
            assertEquals(Screen.Sources, h.controller.state.value.screen)
            h.controller.playSource(h.controller.state.value.sources.first { it.id == "first" })
            h.settle()
            val firstPlayback = assertNotNull(h.controller.state.value.playback)
            assertEquals(savedPosition, firstPlayback.positionMillis)
            firstPlayback.place.sought(120_000, chosen = true)
            h.controller.observePlaybackFor(firstPlayback, PlayerFact.Progress(120_000, 600_000))
            h.controller.chooseAnotherSource()
            h.controller.pickPlayerSource(h.controller.state.value.sources.first { it.id == "second" })
            h.settle()
            val second = assertNotNull(h.controller.state.value.playback)
            assertEquals("second", h.controller.state.value.playingSource?.id)
            assertEquals(120_000L, second.positionMillis)
            assertTrue(second.startChosen)
        } finally { h.close() }
    }
}
