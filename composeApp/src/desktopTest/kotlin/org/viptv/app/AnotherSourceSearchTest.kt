package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

class AnotherSourceSearchTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:7", title = "Movie", badges = emptyList())
    private val plain = SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720)
    private val best = SourceCandidate("best", "addon:best", "Best", quality_height = 2160)
    private val cast = SourceCandidate("cast", "addon:cast", "Cast", quality_height = 1080)
    private val rows = listOf(plain, best)

    private class Device(fixture: LocalSetupFixture, private val rows: List<SourceCandidate>, @Volatile var empty: Boolean = false,
        @Volatile var failure: Exception? = null) : LocalConnection by fixture.local {
        val searched = EngineRequests<String>()
        val started = CompletableDeferred<Unit>()
        @Volatile var gate: CompletableDeferred<Unit>? = null
        @Volatile var firstBatch: List<SourceCandidate> = emptyList()
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            searched += card.identity.id
            started.complete(Unit)
            firstBatch.takeIf { it.isNotEmpty() }?.let { publish(SourcesOutcome(it)) }
            gate?.await()
            failure?.let { throw it }
            if (empty) return SourcesOutcome(emptyList()).also(publish)
            return SourcesOutcome(rows).also(publish)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    @Test fun aCastPlayHereSearchesEverySourceAndKeepsTheCastRowPlayingInTheList() {
        runBlocking<Unit> {
            val fixture = LocalSetupFixture()
            val device = Device(fixture, rows)
            val controller = fixture.controller { device }
            controller.local = device
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
            try {
                ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
                awaitState(what = "the cast source playing here") { controller.state.value.run { screen == Screen.Player && playback != null } }
                val playing = requireNotNull(controller.state.value.playback)
                assertEquals(listOf(cast.id), controller.state.value.sources.map { it.id })

                val gate = CompletableDeferred<Unit>()
                device.gate = gate
                device.firstBatch = listOf(plain)
                controller.chooseAnotherSource()
                awaitState(what = "the first discovered row beside the cast row") {
                    controller.state.value.run { playerSources && findingSources && sources.any { it.id == plain.id } }
                }
                val during = controller.state.value
                assertEquals(cast.id, during.playingSource?.id)
                assertTrue(during.sources.any { it.id == cast.id }, "the playing source stays listed while the search runs")
                assertSame(playing, during.playback, "playback never reloads while the search runs")

                gate.complete(Unit)
                awaitState(what = "the finished source search") {
                    controller.state.value.run { !findingSources && sourceListOwner?.complete == true }
                }
                val listed = controller.state.value
                assertEquals(setOf(cast.id, plain.id, best.id), listed.sources.map { it.id }.toSet())
                assertEquals(cast.id, listed.playingSource?.id)
                assertTrue(listed.playingSource?.id in listed.sources.map { it.id })
                assertSame(playing, listed.playback)
                assertEquals(listOf(movie.identity.id), device.searched.snapshot())
            } finally { fixture.close(controller) }
        }
    }

    @Test fun aSearchThatFindsNothingLeavesThePlayingSourceAndDoesNotSearchAgain() {
        runBlocking<Unit> {
            val fixture = LocalSetupFixture()
            val device = Device(fixture, rows, empty = true)
            val controller = fixture.controller { device }
            controller.local = device
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
            try {
                ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
                awaitState(what = "the cast source playing here") { controller.state.value.run { screen == Screen.Player && playback != null } }
                val playing = requireNotNull(controller.state.value.playback)
                val gate = CompletableDeferred<Unit>()
                device.gate = gate
                controller.chooseAnotherSource()
                awaitState(what = "the empty source search starting") { device.searched.size == 1 }
                assertEquals(listOf(cast.id), controller.state.value.sources.map { it.id })
                assertSame(playing, controller.state.value.playback)
                gate.complete(Unit)
                awaitState(what = "the finished empty search") {
                    controller.state.value.run { !findingSources && sourceListOwner?.complete == true }
                }
                assertEquals(listOf(cast.id), controller.state.value.sources.map { it.id }, "an empty search leaves the playing source listed")
                assertEquals(cast.id, controller.state.value.playingSource?.id)
                assertSame(playing, controller.state.value.playback)

                controller.closePlayerSources()
                controller.chooseAnotherSource()
                assertHolds(300.milliseconds, "no new search for a fully searched list") { device.searched.size == 1 }
                assertTrue(controller.state.value.playerSources)
                assertEquals(listOf(cast.id), controller.state.value.sources.map { it.id })
            } finally { fixture.close(controller) }
        }
    }

    @Test fun aFailedSearchLeavesThePlayingSourceListedInThePlayerPicker() {
        runBlocking<Unit> {
            val fixture = LocalSetupFixture()
            val device = Device(fixture, rows, failure = LocalFailure("Couldn’t load sources."))
            val controller = fixture.controller { device }
            controller.local = device
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
            try {
                ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
                awaitState(what = "the cast source playing here") { controller.state.value.run { screen == Screen.Player && playback != null } }
                val playing = requireNotNull(controller.state.value.playback)
                controller.chooseAnotherSource()
                awaitState(what = "the failed source search") { controller.state.value.run { error != null && !findingSources } }
                val failed = controller.state.value
                assertEquals(Screen.Player, failed.screen, "a failed search keeps the in-player picker over the player")
                assertTrue(failed.playerSources)
                assertEquals(listOf(cast.id), failed.sources.map { it.id }, "a failed search leaves the playing source listed")
                assertEquals(cast.id, failed.playingSource?.id)
                assertSame(playing, failed.playback)
                assertFalse(failed.sourceListComplete(), "a failed search can be retried")
            } finally { fixture.close(controller) }
        }
    }

    @Test fun aFullySearchedListOpensWithoutANewSearch() {
        runBlocking<Unit> {
            val fixture = LocalSetupFixture()
            val device = Device(fixture, rows)
            val controller = fixture.controller { device }
            controller.local = device
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
            try {
                controller.playTitle(movie)
                awaitState(what = "the searched source list") {
                    controller.state.value.run { screen == Screen.Sources && !findingSources && sources.size == 2 && sourceListOwner?.complete == true }
                }
                val searched = device.searched.size
                controller.playSource(plain)
                awaitState(what = "the picked source playing") { controller.state.value.run { screen == Screen.Player && playback != null } }
                val playing = requireNotNull(controller.state.value.playback)

                controller.chooseAnotherSource()
                assertHolds(300.milliseconds, "no new search for a fully searched list") { device.searched.size == searched }
                val listed = controller.state.value
                assertTrue(listed.playerSources)
                assertEquals(setOf(plain.id, best.id), listed.sources.map { it.id }.toSet())
                assertEquals(plain.id, listed.playingSource?.id)
                assertSame(playing, listed.playback)
            } finally { fixture.close(controller) }
        }
    }
}
