package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseAnotherSource
import org.viptv.app.state.closePlayerSources
import org.viptv.app.state.disconnect
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSourceSearchTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:7", title = "Movie", badges = emptyList())
    private val rows = listOf(
        SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720),
        SourceCandidate("best", "addon:best", "Best", quality_height = 2160),
    )

    private class Device(fixture: LocalSetupFixture, private val rows: List<SourceCandidate>) : LocalConnection by fixture.local {
        val searched = EngineRequests<Int>()
        @Volatile var gates: List<CompletableDeferred<Unit>> = emptyList()
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            searched += searched.size + 1
            gates.getOrNull(searched.size - 1)?.await()
            return SourcesOutcome(rows).also(publish)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private fun TestScope.turnUntil(what: String, condition: () -> Boolean) {
        repeat(64) {
            if (condition()) return
            runCurrent()
        }
        assertTrue(condition(), what)
    }

    @Test fun aPickerReopenedWhileTheClosedSearchUnwindsKeepsShowingItsSearch() = runTest {
        val fixture = LocalSetupFixture()
        val device = Device(fixture, rows)
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        device.gates = listOf(first, second)
        val controller = fixture.controller(backgroundScope) { device }
        controller.local = device
        controller.capability = { DeviceCapability() }
        controller.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "owner", localMode = true,
            sourceTitle = movie, playback = PlaybackInput("playing", "https://media.example/playing.mp4", profileId = "owner"),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try {
            controller.chooseAnotherSource()
            turnUntil("the picker search starts") { device.searched.size == 1 }
            val closed = requireNotNull(controller.playerSourcesJob)
            assertTrue(controller.state.value.findingSources)

            controller.closePlayerSources()
            controller.chooseAnotherSource()
            turnUntil("the reopened picker searches again") { closed.isCompleted && device.searched.size == 2 }
            assertTrue(controller.state.value.findingSources,
                "the cancelled search cleared findingSources for the search that replaced it")

            second.complete(Unit)
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            assertFalse(controller.state.value.findingSources)
            assertEquals(setOf("plain", "best"), controller.state.value.sources.map { it.id }.toSet())
        } finally {
            first.complete(Unit)
            second.complete(Unit)
            controller.disconnect()
            fixture.local.close()
            fixture.directory.toFile().deleteRecursively()
        }
    }
}
