package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class PlayerEpisodeSwitchTest {
    private val series = Card(MediaIdentity("series", "series", emptyList()), provider_id = "test", title = "Series", badges = emptyList())
    private fun episode(number: Long) = series.copy(identity = MediaIdentity("episode-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = series.identity, title = "Episode $number", direct_play = true)
    private val second = episode(2)
    private val source = SourceCandidate("episode-2-release", "test", "Episode two release")
    private val old = PlaybackInput("old", "file:///old.mp4", profileId = "default")
    private fun setup(fixture: LocalSetupFixture, open: suspend (String) -> PlaybackInput): ApplicationController {
        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome =
                SourcesOutcome(listOf(source))
            override suspend fun rankSources(profile: String, candidates: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(candidates)
            override suspend fun openSource(id: String): PlaybackInput = open(id)
        }
        return ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also {
            it.local = device
            it.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "default", localMode = true,
                playback = old, playingSource = SourceCandidate("episode-1-release", "test", "First release"), sourceTitle = episode(1), detail = DetailSnapshot(series, episodes = listOf(episode(1), second)),
                preferences = PreferencesSnapshot())
        }
    }

    @Test fun cancellationFencesLateAdmissionAndLeavesCurrentPicture() {
        val fixture = LocalSetupFixture()
        val resolve = CompletableDeferred<PlaybackInput>()
        var count = 0
        val controller = setup(fixture) { count++; withContext(NonCancellable) { resolve.await() } }
        try {
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertSame(old, controller.state.value.playback)
            assertEquals(EpisodeSwitchPhase.Opening, controller.episodeSwitch.value?.phase)
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertEquals(1, count)
            fixture.clock.act {
                controller.cancelEpisodeSwitch()
                resolve.complete(PlaybackInput("late", "file:///late.mp4", profileId = "default"))
            }
            assertNull(controller.episodeSwitch.value)
            assertSame(old, controller.state.value.playback)
            assertEquals("episode-1", controller.state.value.sourceTitle?.identity?.id)
        } finally { fixture.close(controller) }
    }

    @Test fun aFailedAdmissionKeepsTheOldPlaybackAndTheSameRowCanRetry() {
        val fixture = LocalSetupFixture()
        var count = 0
        val controller = setup(fixture) {
            if (++count == 1) error("Unavailable")
            PlaybackInput("second", "file:///new.mp4", profileId = "default")
        }
        try {
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertEquals(EpisodeSwitchPhase.Failed, controller.episodeSwitch.value?.phase)
            assertSame(old, controller.state.value.playback)
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertNull(controller.episodeSwitch.value)
            assertEquals("episode-2", controller.state.value.sourceTitle?.identity?.id)
            assertEquals("second", controller.state.value.playback?.id)
            assertEquals(2, count)
        } finally { fixture.close(controller) }
    }

    @Test fun aDecoderFailureBeforePresentationReopensThePreviousEpisodeAtItsPlace() {
        val fixture = LocalSetupFixture()
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        try {
            fixture.clock.act {
                controller.observePlaybackFor(old, PlayerFact.Progress(36_500, 120_000))
                controller.choosePlayerEpisode(second)
            }
            val attempted = assertNotNull(controller.state.value.playback)
            assertEquals("episode-2-release", attempted.id)
            fixture.clock.act { controller.observePlaybackFor(attempted, PlayerFact.Failed) }
            val restored = assertNotNull(controller.state.value.playback)
            assertEquals("episode-1-release", restored.id)
            assertEquals(36_500L, restored.positionMillis)
            assertEquals(EpisodeSwitchPhase.Failed, controller.episodeSwitch.value?.phase)
            assertTrue(restored.returnToEpisodePicker)
        } finally { fixture.close(controller) }
    }

}
