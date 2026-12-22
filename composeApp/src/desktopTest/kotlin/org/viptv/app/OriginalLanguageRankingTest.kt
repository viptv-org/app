package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class OriginalLanguageRankingTest {
    private val japanese = CardMetadata(original_language = "ja")
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "fixture", title = "Movie", badges = emptyList())
    private val series = Card(MediaIdentity("show", "series", emptyList()), provider_id = "fixture", title = "Show", badges = emptyList())
    private val episode = series.copy(identity = MediaIdentity("show:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        title = "Episode 1", parent_identity = series.identity)
    private val rows = listOf(SourceCandidate("a", "addon:a", "Source a", quality_height = 1080),
        SourceCandidate("b", "addon:b", "Source b", quality_height = 1080))

    private fun runWith(detail: DetailSnapshot,
        act: suspend TestScope.(ApplicationController, List<RankingContext>) -> Unit) = runTest {
        val fixture = LocalSetupFixture()
        val contexts = RecordedList<RankingContext>()
        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                publish(SourcesOutcome(rows))
                return SourcesOutcome(rows)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
                contexts += context
                return RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            }
            override suspend fun openSource(id: String): PlaybackInput =
                PlaybackInput(id, "https://media.example/$id", profileId = "default")
        }
        val controller = ApplicationController(backgroundScope, fixture.store, localFactory = { device })
        controller.local = device
        controller.capability = { DeviceCapability() }
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true, detail = detail,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
        try { act(controller, contexts) } finally { fixture.close(controller) }
    }

    private fun TestScope.play(controller: ApplicationController, card: Card) {
        controller.playTitle(card)
        runCurrent()
        advanceTimeBy(BEST_MATCH_GRACE_MILLIS)
        runCurrent()
    }

    @Test fun playRanksWithTheTitlesOriginalLanguage() {
        val title = movie.copy(metadata = japanese)
        runWith(DetailSnapshot(title, episodes = emptyList())) { controller, contexts ->
            play(controller, title)
            assertEquals(listOf<String?>("ja"), contexts.map { it.originalLanguage }.distinct())
        }
    }

    @Test fun anEpisodeWithoutALanguageUsesItsLoadedSeries() =
        runWith(DetailSnapshot(series.copy(metadata = japanese), episodes = listOf(episode))) { controller, contexts ->
            play(controller, episode)
            assertEquals(listOf<String?>("ja"), contexts.map { it.originalLanguage }.distinct())
        }

    @Test fun anotherTitlesDetailNeverNamesTheLanguage() =
        runWith(DetailSnapshot(series.copy(metadata = japanese), episodes = listOf(episode))) { controller, _ ->
            assertNull(controller.rankingContext("default", movie).originalLanguage)
            assertEquals("ko", controller.rankingContext("default", episode.copy(metadata = CardMetadata(original_language = "ko"))).originalLanguage)
        }

    @Test fun anUnknownLanguageStaysUnknown() =
        runWith(DetailSnapshot(movie, episodes = emptyList())) { controller, contexts ->
            play(controller, movie)
            assertEquals(listOf<String?>(null), contexts.map { it.originalLanguage }.distinct())
        }
}
