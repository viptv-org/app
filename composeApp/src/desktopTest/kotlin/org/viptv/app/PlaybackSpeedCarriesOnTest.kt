package org.viptv.app

import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class PlaybackSpeedCarriesOnTest {
    private val series = show("series")
    private val plain = ProfilePreferences(source_selection = "best")

    private fun show(id: String) = Card(MediaIdentity(id, "series", emptyList()), provider_id = "test", title = "Quiet Orbit", badges = emptyList())
    private fun episode(number: Long, of: Card = series) = of.copy(identity = MediaIdentity("${of.identity.id}-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = of.identity, title = "Episode $number")

    private inner class Watching(private val fixture: LocalSetupFixture, preferences: ProfilePreferences) {
        var live = false
        val saved = RecordedList<ProfilePreferences>()
        private var opened = 0
        private val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit) = SourcesOutcome(listOf(release(card))).also(publish)
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext) =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            override suspend fun openSource(id: String) = PlaybackInput("$id-${++opened}", "file:///$id.mkv", live = live)
            override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
            override suspend fun subtitles(profile: String, card: Card) = SubtitleSnapshot(Scope("", "", "", 0), emptyList(), emptyList(), complete = true)
            override suspend fun updateProfilePreferences(profile: String, revision: Long, preferences: ProfilePreferences): PreferencesSnapshot {
                saved += preferences
                return PreferencesSnapshot(revision + 1, preferences)
            }
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also {
            it.local = device
            it.capability = { DeviceCapability() }
            it.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "one", localMode = true,
                preferences = PreferencesSnapshot(1, preferences))
        }
        val input get() = assertNotNull(controller.state.value.playback, "nothing plays: ${controller.state.value.run { "$screen, $error, $playbackFailure, finding=$findingSources, title=${sourceTitle?.identity?.id}, episodes=${detail?.episodes?.size}, bestMatch=${bestMatch != null}" }}")

        private fun release(card: Card) = SourceCandidate("${card.identity.id}-release", "addon:release", "Harbor release", quality_height = 1080)

        fun act(action: ApplicationController.() -> Unit) = fixture.clock.act { controller.action() }

        fun open(card: Card) {
            act {
                mutable.value = mutable.value.copy(screen = Screen.Sources, sources = listOf(release(card)), sourceTitle = card, sourceReturnScreen = Screen.Details,
                    detail = DetailSnapshot(card.copy(identity = requireNotNull(card.parent_identity), parent_identity = null),
                        episodes = (1L..5L).map { episode(it, card.copy(identity = requireNotNull(card.parent_identity), parent_identity = null)) }))
                playSource(release(card))
            }
            plays(card)
        }

        fun plays(card: Card) {
            assertEquals(card.identity.id, controller.state.value.sourceTitle?.identity?.id)
            fixture.clock.act { controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted)) }
        }

        fun next(card: Card) { act { playEpisode(card) }; plays(card) }
        fun choose(card: Card) { act { choosePlayerEpisode(card) }; plays(card) }

        fun pick(speed: Double) { input.viewerChoseSpeed(speed) }
    }

    private fun watch(preferences: ProfilePreferences = plain, story: Watching.() -> Unit) {
        val fixture = LocalSetupFixture()
        val watching = Watching(fixture, preferences)
        try { watching.story() } finally { fixture.close(watching.controller) }
    }

    @Test fun theChosenSpeedLastsThroughTheNextEpisode() = watch {
        open(episode(1))
        assertEquals(1.0, input.chosenSpeed)
        pick(1.5)
        assertEquals(1.5, input.chosenSpeed)
        next(episode(2))
        assertEquals(1.5, input.chosenSpeed, "the new player of the next episode")
        act { observePlaybackFor(input, PlayerFact.Properties(1f, 1.0, 1f)) }
        assertEquals(1.5, input.chosenSpeed, "the new player's first report of 1x")
        next(episode(3))
        assertEquals(1.5, input.chosenSpeed, "and the one after it")
    }

    @Test fun theChosenSpeedLastsThroughAnEpisodeChosenInThePlayer() = watch {
        open(episode(1))
        pick(1.5)
        choose(episode(4))
        assertEquals(1.5, input.chosenSpeed, "the picked episode")
        next(episode(5))
        assertEquals(1.5, input.chosenSpeed, "after the picked episode")
    }

    @Test fun anotherSourceOfTheSameEpisodeKeepsTheSpeed() = watch {
        open(episode(1))
        pick(1.5)
        act { playSource(SourceCandidate("series-1-second", "addon:second", "Other release", quality_height = 720)) }
        plays(episode(1))
        assertEquals(1.5, input.chosenSpeed, "another source of the same episode")
    }

    @Test fun everyReopeningOfTheSameFilmKeepsTheSpeed() = watch {
        open(episode(1))
        pick(1.5)
        act { mutable.value = mutable.value.copy(playbackFailure = PlaybackFailure.Failed) }
        act { tryPlaybackAgain() }
        assertEquals(1.5, input.chosenSpeed, "after Try again")
        act { retrySource(requireNotNull(controller.state.value.playingSource)) }
        plays(episode(1))
        assertEquals(1.5, input.chosenSpeed, "after opening the source again")
        input.reopenAt(60_000, plain)
        assertEquals(1.5, input.chosenSpeed, "after coming back to the film")
        assertEquals(emptyList(), saved, "the speed was written to the profile")
        assertEquals(plain, controller.state.value.preferences?.preferences)
    }

    @Test fun theNextEpisodesSourceListKeepsTheSpeedAndLeavingItEndsIt() = watch(plain.copy(source_selection = "ask", remembered_source_reuse = false)) {
        open(episode(1))
        pick(1.5)
        act { playEpisode(episode(2)) }
        assertEquals(Screen.Sources, controller.state.value.screen)
        act { playSource(assertNotNull(controller.state.value.sources.firstOrNull())) }
        plays(episode(2))
        assertEquals(1.5, input.chosenSpeed, "the source chosen for the next episode")
        act { playEpisode(episode(3)) }
        assertEquals(Screen.Sources, controller.state.value.screen)
        act { backSources() }
        open(episode(3))
        assertEquals(1.0, input.chosenSpeed, "after leaving the source list")
    }

    @Test fun aClosedPlayerStartsTheNextFilmAtNormalSpeed() = watch {
        open(episode(1))
        pick(1.5)
        act { closePlayer() }
        open(episode(2))
        assertEquals(1.0, input.chosenSpeed, "after the player was closed")
        pick(1.5)
        act { navigate(Screen.Home) }
        open(episode(3))
        assertEquals(1.0, input.chosenSpeed, "after leaving for another page")
    }

    @Test fun aLiveChannelPlaysAtNormalSpeed() = watch {
        live = true
        open(episode(1))
        assertEquals(1.0, input.chosenSpeed)
        pick(1.5)
        assertEquals(1.0, input.chosenSpeed, "a live channel cannot change speed")
        next(episode(2))
        assertEquals(1.0, input.chosenSpeed, "and the next channel starts at normal speed")
    }

    @Test fun aSpeedOutsideTheMenuIsKeptWithinTheMenusRange() = watch {
        open(episode(1))
        pick(8.0)
        assertEquals(2.0, input.chosenSpeed)
        pick(0.1)
        assertEquals(0.25, input.chosenSpeed)
    }
}
