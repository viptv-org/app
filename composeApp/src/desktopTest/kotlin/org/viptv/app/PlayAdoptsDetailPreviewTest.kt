package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class PlayAdoptsDetailPreviewTest {
    private val series = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Fixture show", badges = emptyList())
    private fun episode(number: Long) = series.copy(identity = MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity, title = "Episode $number")
    private val details = DetailSnapshot(series, episodes = listOf(episode(1), episode(2)))
    private fun row(id: String, quality: Long = 1080) = SourceCandidate(id, "addon:$id", "Source $id", quality_height = quality, delivery = "torrent")

    private class Batch(val rows: List<SourceCandidate>, val after: CompletableDeferred<Unit>? = null, val fails: Boolean = false)

    private fun byQuality(rows: List<SourceCandidate>) = rows.sortedByDescending { it.quality_height }.let { RankedSources(it, interimSourceGroups(it)) }

    private inner class Harness(selection: String = "best", private val searches: (call: Int, card: Card) -> List<Batch>) {
        val fixture = LocalSetupFixture()
        val searched = EngineRequests<String>()
        val opened = EngineRequests<String>()
        val rankings = EngineRequests<RankingContext>()
        @Volatile var openedAt: TimeSource.Monotonic.ValueTimeMark? = null
        @Volatile var rank: suspend (List<SourceCandidate>, RankingContext) -> RankedSources = { rows, _ -> byQuality(rows) }
        val device = object : LocalConnection by fixture.local {
            override suspend fun bootstrap(profile: String?) =
                Bootstrap(listOf(Profile("default", "Default", null), Profile("second", "Second", null)), profile, null, library = emptyList())
            override suspend fun refreshHome(profile: String) =
                HomeSnapshot(Scope("local", "device", profile, 1), 1, rows = emptyList(), complete = true)
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot = details
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                val batches = searches(searched.size, card)
                searched += card.identity.id
                var rows = emptyList<SourceCandidate>()
                for (batch in batches) {
                    batch.after?.await()
                    if (batch.fails) throw LocalFailure("Providers did not answer.")
                    rows = rows + batch.rows
                    publish(SourcesOutcome(rows))
                }
                return SourcesOutcome(rows)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
                rankings += context
                return rank(sources, context)
            }
            override suspend fun openSource(id: String): PlaybackInput {
                openedAt = TimeSource.Monotonic.markNow()
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { controller ->
            controller.local = device
            controller.bestMatchGraceMillis = 60_000
            controller.bestMatchCapMillis = 60_000
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true,
                detail = details, detailReturnScreen = Screen.Library, navBack = listOf(BackEntry(Screen.Library)),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = selection)))
        }
        val state get() = controller.state.value

        suspend fun searching(times: Int = 1) = awaitState(what = "search number $times") { searched.size == times }
        suspend fun previewRows() = awaitState(what = "the preview's first rows") { state.detailSourcePreview?.rows?.isNotEmpty() == true }
        suspend fun previewSettled() = awaitState(what = "the preview to settle") { state.detailSourcePreview?.settled == true }
        suspend fun awaitOpened(): List<String> { awaitState(what = "a source to open") { opened.isNotEmpty() }; return opened.toList() }
        fun failRankings(times: Int) {
            val ranked = rank
            rank = { rows, context -> if (rankings.size <= times) throw LocalFailure("Ranking did not answer.") else ranked(rows, context) }
        }
        suspend fun settledUnranked(card: Card = series, failures: Int = 1) {
            failRankings(failures)
            controller.previewDetailSources(card)
            previewSettled()
            assertEquals(listOf("a", "b"), state.detailSourcePreview?.rows?.map { it.id }, "The preview keeps the rows it could not rank")
        }
    }

    private fun harness(selection: String = "best", searches: (call: Int, card: Card) -> List<Batch>, block: suspend Harness.() -> Unit) = runBlocking<Unit> {
        val harness = Harness(selection, searches)
        try { harness.block() } finally { harness.fixture.close(harness.controller) }
    }

    private enum class Pressed { BeforeThePreviewSearches, BeforeTheFirstRows, BetweenTwoAddons }

    @Test fun anEarlyPlayStartsWhatItAlwaysStartedFromOneSearch() {
        val early = listOf(row("low", 720), row("mid", 1080))
        val late = listOf(row("top", 2160))
        var alone = emptyList<String>()
        harness(searches = { _, _ -> listOf(Batch(early), Batch(late)) }) {
            controller.playTitle(series)
            alone = awaitOpened()
        }
        assertEquals(listOf("top"), alone)
        for (pressed in Pressed.entries) {
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            harness(searches = { _, _ -> listOf(Batch(early, after = first), Batch(late, after = second)) }) {
                controller.previewDetailSources(series)
                if (pressed != Pressed.BeforeThePreviewSearches) searching()
                if (pressed == Pressed.BetweenTwoAddons) { first.complete(Unit); previewRows() }
                controller.playTitle(series)
                first.complete(Unit); second.complete(Unit)
                assertEquals(alone, awaitOpened(), "$pressed: the same rows start the same source")
                assertEquals(listOf("show:1:1"), searched.toList(), "$pressed: Play joins the search Details already runs")
            }
        }
    }

    @Test fun aFullMatchTheRunningPreviewFindsStartsWithoutWaitingForItsSlowestAddon() {
        val rows = CompletableDeferred<Unit>()
        harness(searches = { _, _ -> listOf(Batch(listOf(row("full")), after = rows), Batch(listOf(row("late")), after = CompletableDeferred())) }) {
            controller.bestMatchGraceMillis = 300
            rank = { found, _ -> byQuality(found).copy(bestMatchFullyMatches = true) }
            controller.previewDetailSources(series)
            searching()
            controller.playTitle(series)
            rows.complete(Unit)
            assertEquals(listOf("full"), awaitOpened())
            assertEquals(1, searched.size)
        }
    }

    @Test fun theStartCapKeepsCountingFromThePreviewsFirstRow() {
        harness(searches = { _, _ -> listOf(Batch(listOf(row("a"))), Batch(listOf(row("late")), after = CompletableDeferred())) }) {
            controller.bestMatchCapMillis = 3_000
            controller.previewDetailSources(series)
            previewRows()
            delay(3_000)
            val pressed = TimeSource.Monotonic.markNow()
            controller.playTitle(series)
            assertEquals(listOf("a"), awaitOpened())
            assertTrue(requireNotNull(openedAt) - pressed < 3_000.milliseconds, "The viewer already waited out the cap while reading Details")
            assertEquals(1, searched.size)
        }
    }

    @Test fun playShowsItsPendingStateInTheSameCall() {
        harness(searches = { _, _ -> listOf(Batch(emptyList(), after = CompletableDeferred())) }) {
            controller.previewDetailSources(series)
            searching()
            controller.playTitle(series)
            val now = state
            assertEquals(Screen.Player, now.screen)
            assertTrue(now.findingSources)
            assertTrue(now.playPending(series))
        }
    }

    @Test fun alwaysAskFillsThePickerFromTheRunningPreview() {
        val second = CompletableDeferred<Unit>()
        harness("ask", { _, _ -> listOf(Batch(listOf(row("a", 720))), Batch(listOf(row("b")), after = second)) }) {
            controller.previewDetailSources(series)
            previewRows()
            controller.playTitle(series)
            assertEquals(Screen.Sources, state.screen)
            assertEquals(listOf("a"), state.sources.map { it.id }, "The picker opens with the preview's rows in the same call")
            assertTrue(state.findingSources)
            second.complete(Unit)
            awaitState(what = "the picker to finish") { !state.findingSources }
            assertEquals(listOf("b", "a"), state.sources.map { it.id })
            assertTrue(state.sourceListComplete())
            assertEquals(1, searched.size)
            assertTrue(opened.isEmpty())
        }
    }

    @Test fun leavingDetailsWhileAdoptingStartsNothing() {
        val rows = CompletableDeferred<Unit>()
        harness(searches = { _, _ -> listOf(Batch(listOf(row("a")), after = rows)) }) {
            controller.previewDetailSources(series)
            searching()
            controller.playTitle(series)
            controller.navigate(Screen.Search)
            rows.complete(Unit)
            assertHolds(600.milliseconds, "a left title starting nothing") { opened.isEmpty() && state.screen == Screen.Search && !state.findingSources }
            assertNull(state.detailSourcePreview)
        }
    }

    @Test fun playingAnotherEpisodeWhileAdoptingStartsOnlyThatEpisode() {
        val first = CompletableDeferred<Unit>()
        harness(searches = { _, card -> if (card.identity == episode(1).identity) listOf(Batch(listOf(row("one")), after = first)) else listOf(Batch(listOf(row("two")))) }) {
            controller.previewDetailSources(episode(1))
            searching()
            controller.playTitle(episode(1))
            controller.playTitle(episode(2))
            assertEquals(listOf("two"), awaitOpened())
            first.complete(Unit)
            assertHolds(600.milliseconds, "the first episode staying closed") { opened.toList() == listOf("two") }
            assertEquals("show:1:2", state.sourceTitle?.identity?.id)
            assertEquals(listOf("show:1:1", "show:1:2"), searched.toList())
        }
    }

    @Test fun aPreviewThatMovesToAnotherEpisodeLeavesPlayItsOwnSearch() {
        harness(searches = { call, card -> when {
            card.identity == episode(2).identity -> listOf(Batch(listOf(row("two"))))
            call == 0 -> listOf(Batch(emptyList(), after = CompletableDeferred()))
            else -> listOf(Batch(listOf(row("one"))))
        } }) {
            controller.previewDetailSources(episode(1))
            searching()
            controller.playTitle(episode(1))
            controller.previewDetailSources(episode(2))
            assertEquals(listOf("one"), awaitOpened())
        }
    }

    @Test fun switchingTheProfileWhileAdoptingStartsNothing() {
        val rows = CompletableDeferred<Unit>()
        harness(searches = { _, _ -> listOf(Batch(listOf(row("a")), after = rows)) }) {
            controller.previewDetailSources(series)
            searching()
            controller.playTitle(series)
            controller.run { controller.openProfile("second") }
            awaitState(what = "the second profile") { state.selectedProfile == "second" }
            rows.complete(Unit)
            assertHolds(600.milliseconds, "the other profile starting nothing") { opened.isEmpty() && state.playback == null }
            assertEquals(1, searched.size)
        }
    }

    @Test fun aPreviewThatFailsAfterPlayWasPressedGivesPlayAFreshSearch() {
        val failing = CompletableDeferred<Unit>()
        harness(searches = { call, _ -> if (call == 0) listOf(Batch(emptyList(), after = failing, fails = true)) else listOf(Batch(listOf(row("a")))) }) {
            controller.previewDetailSources(series)
            searching()
            controller.playTitle(series)
            failing.complete(Unit)
            assertEquals(listOf("a"), awaitOpened())
            assertEquals(2, searched.size)
        }
    }

    @Test fun aPreviewThatCannotRankGivesPlayAFreshSearchAtOnce() {
        harness(searches = { call, _ -> listOf(Batch(listOf(row("a", 720), row("b")))) + if (call == 0) listOf(Batch(emptyList(), after = CompletableDeferred())) else emptyList() }) {
            rank = { rows, _ -> if (searched.size == 1) throw LocalFailure("Ranking did not answer.") else byQuality(rows) }
            controller.previewDetailSources(series)
            previewRows()
            controller.playTitle(series)
            assertEquals(listOf("b"), awaitOpened())
            assertEquals(2, searched.size)
        }
    }

    @Test fun aPreviewRankedWithAnotherContextGivesPlayAFreshSearch() {
        harness(searches = { call, _ -> listOf(Batch(listOf(row("a", 2160), row("b")))) + if (call == 0) listOf(Batch(emptyList(), after = CompletableDeferred())) else emptyList() }) {
            controller.bestMatchGraceMillis = 0
            rank = { rows, context ->
                val ordered = rows.sortedByDescending { it.quality_height }.sortedByDescending { it.provider_id == context.providerAffinity }
                RankedSources(ordered, interimSourceGroups(ordered), bestMatchFullyMatches = true)
            }
            controller.previewDetailSources(series)
            previewRows()
            controller.sourceMemory.rememberAffinity("default", "addon:b")
            controller.playTitle(series)
            assertEquals(listOf("b"), awaitOpened(), "The start follows the ranking Play asked for")
            assertEquals(2, searched.size)
        }
    }

    @Test fun cancellingPlayKeepsThePreviewDetailsShows() {
        val rows = CompletableDeferred<Unit>()
        harness(searches = { _, _ -> listOf(Batch(listOf(row("a")), after = rows)) }) {
            controller.previewDetailSources(series)
            searching()
            controller.playTitle(series)
            controller.navigateBack()
            assertEquals(Screen.Details, state.screen)
            rows.complete(Unit)
            previewSettled()
            assertEquals(listOf("a"), state.detailSourcePreview?.rows?.map { it.id })
            assertTrue(opened.isEmpty())
            controller.playTitle(series)
            assertEquals(listOf("a"), awaitOpened())
            assertEquals(1, searched.size)
        }
    }

    private val unranked = listOf(row("a", 720), row("b"))

    @Test fun aSettledPreviewThatCouldNotRankIsRankedAgainWithoutASecondSearch() {
        val rankAgain = CompletableDeferred<Unit>()
        harness(searches = { _, _ -> listOf(Batch(unranked)) }) {
            settledUnranked()
            val ranked = rank
            rank = { rows, context -> rankAgain.await(); ranked(rows, context) }
            controller.playTitle(series)
            val now = state
            assertEquals(Screen.Player, now.screen)
            assertTrue(now.findingSources && now.playPending(series), "Play shows its pending state in the same call")
            rankAgain.complete(Unit)
            assertEquals(listOf("b"), awaitOpened())
            assertEquals(1, searched.size)
        }
    }

    @Test fun aSecondFailedRankingListsTheRowsAndLeavesPlayAnotherTry() {
        harness(searches = { _, _ -> listOf(Batch(unranked)) }) {
            settledUnranked(failures = 2)
            controller.playTitle(series)
            awaitState(what = "the picker to finish") { state.screen == Screen.Sources && !state.findingSources }
            assertEquals(2, rankings.size, "Play ranks the rows once more")
            assertEquals(listOf("a", "b"), state.sources.map { it.id })
            assertTrue(state.sourceListComplete())
            assertNull(state.pendingAction)
            assertTrue(opened.isEmpty())
            controller.navigateBack()
            assertEquals(Screen.Details, state.screen)
            controller.playTitle(series)
            assertEquals(listOf("b"), awaitOpened())
            assertEquals(1, searched.size)
        }
    }

    @Test fun alwaysAskRanksTheRowsASettledPreviewCouldNot() {
        val answer = CompletableDeferred<Unit>()
        harness("ask", { _, _ -> listOf(Batch(unranked)) }) {
            rank = { rows, _ -> answer.await(); byQuality(rows) }
            settledUnranked()
            controller.playTitle(series)
            assertEquals(Screen.Sources, state.screen)
            assertEquals(listOf("a", "b"), state.sources.map { it.id }, "The picker opens with the preview's rows in the same call")
            assertTrue(state.findingSources)
            answer.complete(Unit)
            awaitState(what = "the picker to finish") { !state.findingSources }
            assertEquals(listOf("b", "a"), state.sources.map { it.id })
            assertEquals("b", state.sourceGroups.bestMatchId)
            assertTrue(state.sourceListComplete())
            assertTrue(opened.isEmpty())
            assertEquals(1, searched.size)
        }
    }

    @Test fun rankingASettledPreviewAgainUsesWhatPlayKnowsNow() {
        harness(searches = { _, _ -> listOf(Batch(unranked)) }) {
            rank = { rows, context -> rows.sortedByDescending { it.provider_id == context.providerAffinity }.let { RankedSources(it, interimSourceGroups(it)) } }
            settledUnranked()
            controller.sourceMemory.rememberAffinity("default", "addon:b")
            controller.playTitle(series)
            assertEquals(listOf("b"), awaitOpened())
            assertEquals("addon:b", rankings.toList().last().providerAffinity)
            assertEquals(1, searched.size)
        }
    }

    @Test fun backWhileTheRowsAreRankedAgainStartsNothing() {
        val answer = CompletableDeferred<Unit>()
        harness(searches = { _, _ -> listOf(Batch(unranked)) }) {
            rank = { rows, _ -> answer.await(); byQuality(rows) }
            settledUnranked()
            controller.playTitle(series)
            awaitState(what = "the second ranking") { rankings.size == 2 }
            controller.navigateBack()
            answer.complete(Unit)
            assertHolds(600.milliseconds, "a cancelled Play starting nothing") { opened.isEmpty() && state.screen == Screen.Details && !state.findingSources }
        }
    }

    @Test fun onlyACompleteSearchIsRankedAgain() {
        val broken = CompletableDeferred<Unit>()
        harness(searches = { call, _ -> if (call == 0) listOf(Batch(unranked), Batch(emptyList(), after = broken, fails = true)) else listOf(Batch(unranked + row("c", 2160))) }) {
            failRankings(1)
            controller.previewDetailSources(series)
            previewRows()
            broken.complete(Unit)
            previewSettled()
            controller.playTitle(series)
            assertEquals(listOf("c"), awaitOpened())
            assertEquals(2, searched.size)
        }
    }

    @Test fun anEpisodePickedInThePlayerRanksItsSettledPreviewAgain() {
        harness(searches = { _, card -> listOf(Batch(if (card.identity == episode(1).identity) unranked else listOf(row("two")))) }) {
            settledUnranked(episode(1))
            controller.playTitle(episode(2))
            awaitState(what = "episode 2 to play") { state.playback?.id == "two" }
            controller.playEpisode(episode(1))
            awaitState(what = "episode 1 to open") { opened.size == 2 }
            assertEquals(listOf("two", "b"), opened.toList())
            assertEquals(listOf("show:1:1", "show:1:2"), searched.toList())
        }
    }

    @Test fun theNextEpisodeStartsWhenItsSettledPreviewCouldNotRank() {
        harness(searches = { _, card -> listOf(Batch(if (card.identity == episode(2).identity) unranked else listOf(row("one")))) }) {
            settledUnranked(episode(2))
            controller.playTitle(episode(1))
            awaitState(what = "the next episode") { state.playback?.id == "one" && state.nextEpisode?.identity == episode(2).identity }
            controller.playEpisode(episode(2))
            awaitState(what = "episode 2 to open") { opened.size == 2 }
            assertEquals(listOf("one", "b"), opened.toList())
        }
    }
}
