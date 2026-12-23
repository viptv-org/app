package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class BestMatchStartDeadlineTest {
    private val series = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Fixture show", badges = emptyList())
    private val firstEpisode = series.copy(identity = MediaIdentity("show:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        parent_identity = series.identity, title = "Episode 1")
    private fun row(id: String, quality: Long = 1080, delivery: String = "torrent") =
        SourceCandidate(id, "addon:$id", "Source $id", quality_height = quality, delivery = delivery)

    private class Batch(val rows: List<SourceCandidate>, val after: CompletableDeferred<Unit>? = null, val delayMillis: Long = 0)

    private inner class Harness(private val discoveries: List<List<Batch>>, private val fullyMatching: Set<String> = emptySet()) {
        val fixture = LocalSetupFixture()
        val discovered = EngineRequests<Card>()
        val opened = EngineRequests<String>()
        private val published = EngineRequests<Pair<String, TimeSource.Monotonic.ValueTimeMark>>()
        @Volatile private var openedAt: TimeSource.Monotonic.ValueTimeMark? = null
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot = DetailSnapshot(series, episodes = listOf(firstEpisode))
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                val batches = discoveries[discovered.size.coerceAtMost(discoveries.lastIndex)]
                discovered += card
                var rows = emptyList<SourceCandidate>()
                for (batch in batches) {
                    batch.after?.await()
                    delay(batch.delayMillis)
                    rows = rows + batch.rows
                    val now = TimeSource.Monotonic.markNow()
                    batch.rows.forEach { published += it.id to now }
                    publish(SourcesOutcome(rows))
                }
                return SourcesOutcome(rows)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
                val ordered = sources.sortedByDescending { it.id in fullyMatching }
                return RankedSources(ordered, interimSourceGroups(ordered), bestMatchFullyMatches = ordered.firstOrNull()?.id in fullyMatching)
            }
            override suspend fun openSource(id: String): PlaybackInput {
                openedAt = TimeSource.Monotonic.markNow()
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { controller ->
            controller.local = device
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true,
                detail = DetailSnapshot(series, episodes = listOf(firstEpisode)),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
        }

        suspend fun awaitOpened(): List<String> { awaitState(what = "a source to open") { opened.isNotEmpty() }; return opened.toList() }
        fun openedAfter(row: String): Duration = requireNotNull(openedAt) - published.first { it.first == row }.second
        fun close() = fixture.close(controller)
    }

    private fun harness(discoveries: List<List<Batch>>, fullyMatching: Set<String> = emptySet(), grace: Long = 300, cap: Long = 800,
        block: suspend (Harness) -> Unit) = runBlocking<Unit> {
        val harness = Harness(discoveries, fullyMatching)
        harness.controller.bestMatchGraceMillis = grace
        harness.controller.bestMatchCapMillis = cap
        try { block(harness) } finally { harness.close() }
    }

    @Test fun withoutAFullMatchTheBestRowStartsAtTheCapWhileAnAddonIsStillAnswering() {
        val slow = CompletableDeferred<Unit>()
        harness(listOf(listOf(Batch(listOf(row("a"), row("b", 720))), Batch(listOf(row("late", 2160)), after = slow)))) { harness ->
            harness.controller.playTitle(series)
            assertEquals(listOf("a"), harness.awaitOpened(), "The cap starts the best eligible row without waiting for the slow add-on")
            assertTrue(harness.openedAfter("a") >= 800.milliseconds, "Before the cap the best match may still improve: ${harness.openedAfter("a")}")
            assertFalse(slow.isCompleted)
            slow.complete(Unit)
        }
    }

    @Test fun aFullMatchStartsAfterTheGraceAndNeverWaitsForTheCap() {
        val slow = CompletableDeferred<Unit>()
        harness(listOf(listOf(Batch(listOf(row("a"), row("b", 720))), Batch(listOf(row("late")), after = slow))), fullyMatching = setOf("a"),
            grace = 300, cap = 60_000) { harness ->
            harness.controller.playTitle(series)
            assertEquals(listOf("a"), harness.awaitOpened())
            assertTrue(harness.openedAfter("a") >= 300.milliseconds, "Within the grace a better full match may still arrive: ${harness.openedAfter("a")}")
            assertFalse(slow.isCompleted)
            slow.complete(Unit)
        }
    }

    @Test fun theGraceRunsFromTheFirstFullMatchAndABetterFullMatchWithinItTakesTheStart() {
        val slow = CompletableDeferred<Unit>()
        harness(listOf(listOf(Batch(listOf(row("plain"))), Batch(listOf(row("full")), delayMillis = 500),
            Batch(listOf(row("better")), delayMillis = 200), Batch(emptyList(), after = slow))),
            fullyMatching = setOf("full", "better"), grace = 600, cap = 60_000) { harness ->
            harness.controller.playTitle(series)
            val opened = harness.awaitOpened()
            assertTrue(opened.single() in setOf("full", "better"), opened.toString())
            assertTrue(harness.openedAfter("full") >= 600.milliseconds,
                "The grace counts from the first full match, not from discovery start: ${harness.openedAfter("full")}")
            assertFalse(slow.isCompleted)
            slow.complete(Unit)
        }
    }

    @Test fun playFromDetailsStartsTheSettledPreviewAtOnceWithoutASecondDiscovery() {
        harness(listOf(listOf(Batch(listOf(row("a"), row("b", 720))))), grace = 60_000, cap = 60_000) { harness ->
            harness.controller.previewDetailSources(series)
            withTimeout(WAIT_TIMEOUT) { harness.controller.state.first { it.detailSourcePreview?.settled == true } }
            harness.controller.playTitle(series)
            assertEquals(listOf("a"), harness.awaitOpened(), "A finished preview is a finished discovery")
            assertEquals(1, harness.discovered.size, "Play reuses the rows Details already found")
        }
    }

    @Test fun playFromDetailsStartsAtOnceWhenThePreviewsCapHasPassed() {
        val previewSlow = CompletableDeferred<Unit>()
        val playHeld = CompletableDeferred<Unit>()
        harness(listOf(
            listOf(Batch(listOf(row("a"), row("b", 720))), Batch(listOf(row("late")), after = previewSlow)),
            listOf(Batch(listOf(row("a")), after = playHeld))), grace = 100, cap = 300) { harness ->
            harness.controller.previewDetailSources(series)
            withTimeout(WAIT_TIMEOUT) { harness.controller.state.first { it.detailSourcePreview?.rows?.isNotEmpty() == true } }
            delay(400)
            harness.controller.playTitle(series)
            assertEquals(listOf("a"), harness.awaitOpened(), "The cap counts from the preview's first eligible row")
            assertFalse(playHeld.isCompleted, "The start did not wait for Play's own discovery")
            previewSlow.complete(Unit); playHeld.complete(Unit)
        }
    }

    @Test fun alwaysAskSeedsThePickerFromThePreviewAndStartsNothing() {
        harness(listOf(listOf(Batch(listOf(row("a"), row("b", 720)))))) { harness ->
            harness.controller.mutable.value = harness.controller.state.value.copy(
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
            harness.controller.previewDetailSources(series)
            withTimeout(WAIT_TIMEOUT) { harness.controller.state.first { it.detailSourcePreview?.settled == true } }
            harness.controller.playTitle(series)
            assertEquals(listOf("a", "b"), harness.controller.state.value.sources.map { it.id }, "The picker opens with the preview's rows in the same call")
            delay(1_000)
            assertTrue(harness.opened.isEmpty())
            assertEquals(Screen.Sources, harness.controller.state.value.screen)
        }
    }
}
