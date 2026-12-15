package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class PlayerBackStackTest {
    private val parent = Card(MediaIdentity("parent", "series", emptyList()), provider_id = "addon:7", title = "Series", badges = emptyList())
    private fun episode(number: Long) = parent.copy(identity = MediaIdentity("episode-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = parent.identity, title = "Episode $number")
    private val rows = listOf(SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720),
        SourceCandidate("best", "addon:best", "Best", quality_height = 2160))

    private class Device(fixture: LocalSetupFixture, private val rows: List<SourceCandidate>) : LocalConnection by fixture.local {
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            publish(SourcesOutcome(rows))
            return SourcesOutcome(rows)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private fun flow(selection: String, origin: Screen = Screen.Details, block: suspend (ApplicationController) -> Unit) = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val device = Device(fixture, rows)
        val controller = fixture.controller { device }
        controller.local = device
        val behind = if (origin == Screen.Details) Screen.Home else origin
        controller.mutable.value = ApplicationState(screen = origin, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(parent, episodes = (1L..5L).map(::episode)), detailReturnScreen = behind,
            navBack = if (origin == Screen.Details) listOf(BackEntry(Screen.Home)) else emptyList(),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = selection)))
        try { block(controller) } finally { fixture.close(controller) }
    }

    private suspend fun ApplicationController.playing(): ApplicationState {
        while (true) { val job = job ?: break; job.join(); if (this.job === job) break }
        return withTimeout(5_000) { while (state.value.playback == null || state.value.screen != Screen.Player) delay(5); state.value }
    }

    private suspend fun ApplicationController.pick(source: SourceCandidate) {
        withTimeout(5_000) { while (state.value.sources.none { it.id == source.id }) delay(5) }
        playSource(source)
    }

    private fun ApplicationController.back(expected: Screen, why: String) {
        navigateBack()
        assertEquals(expected, state.value.screen, why)
    }

    @Test fun aSourcePickedInThePickerReturnsToThePicker() = flow("ask") { c ->
        c.chooseSource(episode(1))
        assertEquals(Screen.Sources, c.state.value.screen)
        c.pick(rows.first())
        c.playing()
        c.back(Screen.Sources, "the viewer chose this source from the picker")
        c.back(Screen.Details, "the picker closes onto Details")
        c.back(Screen.Home, "Details returns to where it was opened from")
    }

    @Test fun playFromDetailsReturnsToDetails() = flow("best") { c ->
        c.playTitle(episode(1))
        c.playing()
        c.back(Screen.Details, "Play never opened the picker")
        c.back(Screen.Home, "Details returns to where it was opened from")
    }

    @Test fun theNextEpisodeReturnsToDetailsEvenAfterAPickedSource() = flow("best") { c ->
        c.chooseSource(episode(1))
        c.pick(rows.first())
        c.playing()
        c.playEpisode(episode(2))
        val next = c.playing()
        assertEquals("episode-2", next.sourceTitle?.identity?.id)
        c.back(Screen.Details, "no picker was opened for the next episode")
        c.back(Screen.Home, "Details returns to where it was opened from")
    }

    @Test fun anotherEpisodeFromThePlayerKeepsTheOrigin() = flow("best", origin = Screen.Home) { c ->
        c.playTitle(episode(1))
        c.playing()
        c.playEpisode(episode(4))
        val other = c.playing()
        assertEquals("episode-4", other.sourceTitle?.identity?.id)
        c.back(Screen.Details, "the playing episode's Details come first")
        c.back(Screen.Home, "then where playback started")
    }

    @Test fun playbackStartedFromAnyPageReturnsThroughDetailsToThatPage() {
        for (origin in listOf(Screen.Home, Screen.ContinueWatching, Screen.Library, Screen.Search, Screen.Calendar, Screen.Downloads, Screen.Details))
            flow("best", origin = origin) { c ->
                c.playTitle(episode(1))
                c.playing()
                c.back(Screen.Details, "Back from playback started on $origin")
                c.back(if (origin == Screen.Details) Screen.Home else origin, "Details returns to where playback started on $origin")
                assertBackNeverStalls(c)
            }
    }

    @Test fun choosingAnotherSourceOpensThePickerAndItClosesOntoDetails() = flow("best") { c ->
        c.playTitle(episode(1))
        c.playing()
        c.chooseAnotherSource()
        assertEquals(Screen.Sources, c.state.value.screen, "the viewer asked for the picker")
        c.back(Screen.Details, "the picker closes onto Details")
        c.back(Screen.Home, "Details returns to where it was opened from")
    }

    @Test fun aPlayerSettingsVisitKeepsTheOrigin() = flow("best") { c ->
        c.playTitle(episode(1))
        c.playing()
        c.openPlayerSettings()
        assertEquals(Screen.Settings, c.state.value.screen)
        c.back(Screen.Player, "Settings returns to the player")
        c.back(Screen.Details, "the player still returns to Details")
        c.back(Screen.Home, "Details returns to where it was opened from")
    }

    @Test fun detailsAndThePickerNeverReturnToThemselves() = flow("best") { c ->
        for (screen in listOf(Screen.Details, Screen.Sources, Screen.Player)) {
            c.updateState { it.copy(detailReturnScreen = screen, sourceReturnScreen = screen) }
            assertEquals(Screen.Home, c.state.value.detailReturnScreen, "Details recorded $screen as its return")
            assertNotEquals(Screen.Sources, c.state.value.sourceReturnScreen)
            assertNotEquals(Screen.Player, c.state.value.sourceReturnScreen)
        }
        c.back(Screen.Home, "Back from Details always leaves Details")
    }

    private fun assertBackNeverStalls(c: ApplicationController) {
        repeat(6) {
            val before = c.state.value
            if (!before.canNavigateBack()) return
            c.navigateBack()
            val after = c.state.value
            assertTrue(after.screen != before.screen || after.detail != before.detail || after.navBack != before.navBack,
                "Back did nothing on ${before.screen}")
        }
    }
}
