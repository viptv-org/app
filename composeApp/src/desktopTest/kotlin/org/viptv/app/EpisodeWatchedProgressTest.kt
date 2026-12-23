package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

class EpisodeWatchedProgressTest {
    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryFiles : DownloadFiles {
        private var book: String? = null
        override fun size(name: String) = 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private class Write(val episode: Long, val position: Long, val ended: Boolean, val atMillis: Long)

    private class Fixture(val scope: CoroutineScope, withEngine: Boolean = false, scheduler: TestCoroutineScheduler? = null) {
        val writes = EngineRequests<Write>()
        val rejectNext = AtomicBoolean(false)
        @Volatile var refuse: HttpStatusCode? = null
        @Volatile var holdEpisode: Long? = null
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = if (withEngine) DownloadEngine(MemoryFiles(), HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }),
            MutableStateFlow(DownloadNetwork.Unmetered), scope, clock = { FakeDownloads.NOW }) else null
        val controller = ApplicationController(scope, Store(), downloads = engine)
        var now = FakeDownloads.NOW

        val client = HttpClient(MockEngine) {
            engine {
                if (scheduler != null) dispatcher = StandardTestDispatcher(scheduler)
                addHandler { request ->
                    if (request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/progress")) {
                        val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                        val record = Json.decodeFromJsonElement<PlaybackRecord>(body.getValue("record"))
                        writes += Write(record.identity.episode!!.episode, record.position_millis, body.getValue("ended").jsonPrimitive.boolean, record.updated_at_millis)
                        if (record.identity.episode!!.episode == holdEpisode) { held.complete(Unit); release.await() }
                        refuse?.let { return@addHandler respondError(it) }
                        if (rejectNext.compareAndSet(true, false)) { return@addHandler respondError(HttpStatusCode.BadRequest) }
                        respond("{\"ok\":true}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    } else respondError(HttpStatusCode.NotFound)
                }
            }
            configureTransport()
        }

        init {
            controller.connection = RemoteConnection("https://watch.example", Store(), client, browserMode = true)
            controller.clockMillis = { now }
        }

        fun play(episode: Long, next: Card? = null, segments: List<TvSkipRange> = emptyList()): PlaybackInput {
            val input = PlaybackInput("lease-$episode", "https://media.example/$episode", profileId = "C")
            controller.mutable.value = ApplicationState(selectedProfile = "C", screen = Screen.Player, sourceTitle = card(episode),
                playback = input, nextEpisode = next, playbackSegments = PlaybackSegments(input, segments))
            return input
        }

        fun at(position: Long) { now += 1_000; controller.observePlayback(PlayerFact.Progress(position, DURATION)) }

        suspend fun settled(): List<Write> {
            controller.progressJob?.join()
            return writes.snapshot()
        }
    }

    private fun scenario(withEngine: Boolean = false, block: suspend Fixture.() -> Unit) = runBlocking {
        val owner = SupervisorJob()
        try { Fixture(CoroutineScope(owner + Dispatchers.Default), withEngine).block() } finally { owner.cancel() }
    }

    private fun onOneThread(block: suspend Fixture.(TestCoroutineScheduler) -> Unit) = runTest {
        val owner = SupervisorJob()
        try { Fixture(CoroutineScope(owner + StandardTestDispatcher(testScheduler)), withEngine = true, testScheduler).block(testScheduler) }
        finally { owner.cancel() }
    }

    private fun Fixture.sent() = writes.snapshot().map { it.position to it.ended }

    @Test fun pausedPlayerRepeatingAStalePositionWritesItOnceWithItsOriginalTime() = scenario {
        val input = play(16)
        at(STALE)
        val observedAt = now
        repeat(31) { now += 15_000; controller.observePlaybackFor(input, PlayerFact.Progress(STALE, DURATION)); controller.saveProgress(false)?.join() }
        val writes = settled().filter { it.episode == 16L }
        assertEquals(1, writes.size)
        assertEquals(STALE, writes.single().position)
        assertEquals(observedAt, writes.single().atMillis)
    }

    @Test fun pausedPlayerWakingAcrossReauthsAndReopensNeverResendsItsPosition() = scenario {
        play(16)
        at(STALE)
        controller.saveProgress(false)?.join()
        repeat(40) {
            now += 80 * 60_000
            controller.connection = RemoteConnection("https://watch.example", Store(), client, browserMode = true)
            val reopened = play(16)
            repeat(7) { now += 15_000; controller.observePlaybackFor(reopened, PlayerFact.Progress(STALE, DURATION)); controller.saveProgress(false)?.join() }
            controller.suspendPlayback()
        }
        controller.closePlayer()
        assertEquals(listOf(STALE), settled().map { it.position })
    }

    @Test fun anotherTitleAtTheSamePositionIsStillWritten() = scenario {
        play(16)
        at(STALE)
        controller.saveProgress(false)?.join()
        play(17)
        at(STALE)
        controller.saveProgress(false)?.join()
        assertEquals(listOf(16L, 17L), settled().map { it.episode })
    }

    @Test fun aRejectedWriteDoesNotSuppressTheFinalWriteAtTheSamePosition() = scenario {
        play(16)
        at(STALE)
        rejectNext.set(true)
        controller.saveProgress(false)?.join()
        controller.closePlayer()
        val writes = settled()
        assertEquals(2, writes.size)
        assertTrue(writes.all { it.position == STALE && !it.ended })
    }

    @Test fun completionAfterAnUnchangedPositionIsStillWritten() = scenario {
        play(16)
        at(STALE)
        controller.saveProgress(false)?.join()
        controller.observePlayback(PlayerFact.Status("Ended"))
        assertEquals(listOf(false, true), settled().map { it.ended })
    }

    @Test fun reachingTheEndCreditsSavesTheFinishAtOnce() = scenario {
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        at(1_199_000); at(1_201_000); at(1_202_000)
        val finish = settled().single()
        assertTrue(finish.ended, "the episode counts as watched before the credits run out")
        assertEquals(DURATION, finish.position)
    }

    @Test fun aPlayerWakingInTheCreditsNeverFinishesTheEpisodeAgain() = scenario {
        repeat(5) {
            val input = play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
            now += 80 * 60_000
            repeat(3) { now += 15_000; controller.observePlaybackFor(input, PlayerFact.Progress(1_250_000, DURATION)); controller.progressJob?.join() }
            controller.suspendPlayback()
        }
        assertEquals(listOf(true), settled().map { it.ended })
    }

    @Test fun seekingBackOutOfTheCreditsPutsTheEpisodeBackInProgress() = scenario(withEngine = true) {
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        at(1_201_000)
        settled()
        at(600_000)
        controller.saveProgress(false)?.join()
        assertEquals(listOf(DURATION to true, 600_000L to false), settled().map { it.position to it.ended })
        at(1_201_000)
        assertTrue(settled().last().ended, "reaching the credits again finishes it again")
    }

    @Test fun aFinishTheQueueSentFirstIsNotSentAgainByThePlayer() = onOneThread { clock ->
        play(16)
        at(800_000)
        clock.runCurrent()
        scope.launch { controller.syncOfflineProgress() }
        controller.observePlayback(PlayerFact.Status("Ended"))
        clock.runCurrent()
        assertEquals(listOf(DURATION to true), sent())
        controller.closePlayer()
        clock.advanceTimeBy(RETRIES)
        assertEquals(listOf(DURATION to true), sent())
        assertTrue(engine!!.pendingProgress().isEmpty())
    }

    @Test fun aFinishTheQueueSentAfterAnOutageIsNotSentAgainByItsRetryOrTheEnd() = onOneThread { clock ->
        refuse = HttpStatusCode.ServiceUnavailable
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        at(1_201_000)
        clock.runCurrent()
        assertEquals(listOf(DURATION to true), sent().distinct())
        refuse = null
        writes.clear()
        scope.launch { controller.syncOfflineProgress() }
        clock.advanceTimeBy(RETRIES)
        assertEquals(listOf(DURATION to true), sent())
        at(1_430_000)
        controller.observePlayback(PlayerFact.Status("Ended"))
        controller.closePlayer()
        clock.advanceTimeBy(RETRIES)
        assertEquals(listOf(DURATION to true), sent())
    }

    @Test fun aFinishWaitingToBeResentNeverFollowsTheSeekBack() = onOneThread { clock ->
        refuse = HttpStatusCode.ServiceUnavailable
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        at(1_201_000)
        clock.runCurrent()
        refuse = null
        writes.clear()
        holdEpisode = 16
        at(600_000)
        controller.saveProgress(false)
        clock.advanceTimeBy(3_000)
        assertTrue(held.isCompleted, "the retry waits behind the write the server is answering")
        release.complete(Unit)
        clock.advanceTimeBy(RETRIES)
        assertEquals(listOf(DURATION to true, 600_000L to false), sent())
    }

    @Test fun aRewatchSendsItsOwnFinish() = onOneThread { clock ->
        fun end() { at(1_430_000); controller.observePlayback(PlayerFact.Status("Ended")); clock.runCurrent() }
        play(16)
        end()
        controller.replayPlayback()
        at(600_000)
        controller.saveProgress(false)
        end()
        controller.closePlayer()
        play(16)
        controller.completionSeen = false
        end()
        assertEquals(listOf(DURATION to true, 600_000L to false, DURATION to true, DURATION to true), sent())
    }

    @Test fun aFinishTheServerNeverGotStaysOnThisDeviceUntilItIsSent() = scenario(withEngine = true) {
        val engine = requireNotNull(engine)
        refuse = HttpStatusCode.ServiceUnavailable
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        at(1_201_000)
        settled()
        val kept = engine.pendingProgress().single()
        assertTrue(kept.ended && kept.card.identity == card(16).identity, "an app killed during the credits still knows the finish")
        at(600_000)
        controller.saveProgress(false)?.join()
        assertEquals(listOf(true, false), engine.pendingProgress().map { it.ended }, "seeking back is sent after the kept finish")
        at(1_201_000)
        settled()
        refuse = null
        controller.syncOfflineProgress()
        assertTrue(settled().last().ended)
        assertTrue(engine.pendingProgress().isEmpty())
    }

    @Test fun homeMovesToTheNextEpisodeThePlayerKnowsWhenThisOneEnds() = scenario {
        val resuming = card(16).copy(progress = 0.9)
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        controller.mutable.value = controller.state.value.copy(home = homeWith(resuming), nextEpisode = card(17))
        at(1_250_000)
        assertEquals(card(16).identity, controller.state.value.home!!.rows.single().cards.single().identity, "Home waits for the end while the credits run")
        controller.observePlayback(PlayerFact.Status("Ended"))
        settled()
        val shown = controller.state.value.home!!.rows.single().cards.single()
        assertEquals(card(17).identity, shown.identity)
        assertFalse(shown.isFinished())
    }

    @Test fun onlineCompletionSupersedesAnOlderQueuedSnapshotSoItIsNeverReplayed() = scenario(withEngine = true) {
        val engine = requireNotNull(engine)
        val queuedAt = now - 3_600_000
        engine.queueProgress(OfflineProgress("C", card(16), STALE, DURATION, ended = false, atMillis = queuedAt))
        val input = play(16)
        at(1_408_935); at(1_424_076); at(1_427_772)
        controller.observePlayback(PlayerFact.Status("Ended"))
        val completed = settled()
        assertTrue(completed.last().ended, "writes: ${completed.map { Triple(it.episode, it.position, it.ended) }}")
        assertTrue(completed.filter { it.position == STALE }.all { it.atMillis == queuedAt })
        assertTrue(engine.pendingProgress().none { it.card.identity == card(16).identity })
        controller.syncOfflineProgress()
        repeat(31) { controller.observePlaybackFor(input, PlayerFact.Progress(1_431_063, DURATION)); controller.saveProgress(false)?.join() }
        assertEquals(completed, settled())
    }

    @Test fun aReplayInFlightNeverSendsASnapshotTheCompletionSuperseded() = scenario(withEngine = true) {
        val engine = requireNotNull(engine)
        engine.queueProgress(OfflineProgress("C", card(15), DURATION, DURATION, ended = true, atMillis = now - 7_200_000))
        engine.queueProgress(OfflineProgress("C", card(16), STALE, DURATION, ended = false, atMillis = now - 3_600_000))
        holdEpisode = 15
        play(16)
        withTimeout(WAIT_TIMEOUT) { held.await() }
        at(1_427_772)
        controller.observePlayback(PlayerFact.Status("Ended"))
        release.complete(Unit)
        controller.syncOfflineProgress()
        val written = settled()
        val completion = written.indexOfFirst { it.episode == 16L && it.ended }
        assertTrue(completion >= 0, "writes: ${written.map { Triple(it.episode, it.position, it.ended) }}")
        assertTrue(written.drop(completion + 1).none { it.position == STALE }, "writes: ${written.map { Triple(it.episode, it.position, it.ended) }}")
        assertTrue(engine.pendingProgress().isEmpty())
    }

    @Test fun anOlderSnapshotNeverReplacesANewerQueuedOne() = scenario(withEngine = true) {
        val engine = requireNotNull(engine)
        engine.queueProgress(OfflineProgress("C", card(16), DURATION, DURATION, ended = true, atMillis = now))
        engine.queueProgress(OfflineProgress("C", card(16), STALE, DURATION, ended = false, atMillis = now - 60_000))
        assertTrue(engine.pendingProgress().single().ended)
    }

    @Test fun offlineBingeReplaysInEventOrderWithEventTimes() = scenario(withEngine = true) {
        val engine = requireNotNull(engine)
        val base = now - 10 * 3_600_000L
        listOf(18L, 16L, 20L, 17L, 19L).forEach { episode ->
            engine.queueProgress(OfflineProgress("C", card(episode), DURATION, DURATION, ended = true, atMillis = base + episode * 1_500_000))
        }
        controller.mutable.value = ApplicationState(selectedProfile = "C")
        controller.syncOfflineProgress()
        val writes = settled()
        assertEquals(listOf(16L, 17L, 18L, 19L, 20L), writes.map { it.episode })
        assertEquals((16L..20L).map { base + it * 1_500_000 }, writes.map { it.atMillis })
        assertTrue(writes.all { it.ended })
        assertTrue(engine.pendingProgress().isEmpty())
    }

    @Test fun acceptingTheNextEpisodeMarksTheCurrentOneWatched() = scenario {
        play(16, next = card(17))
        at(800_000)
        controller.playEpisode(card(17))
        val first = settled().first()
        assertEquals(16L, first.episode)
        assertTrue(first.ended)
        assertEquals(DURATION, first.position)
    }

    @Test fun pickingAnotherEpisodeMidwayKeepsTheCurrentOneInProgress() = scenario {
        play(16, next = card(17))
        at(800_000)
        controller.playEpisode(card(18))
        val first = settled().first()
        assertEquals(16L, first.episode)
        assertFalse(first.ended)
        assertEquals(800_000L, first.position)
    }

    @Test fun nextEpisodeAfterTheEndKeepsTheEpisodeWatched() = scenario {
        play(16, next = card(17))
        at(1_430_000)
        controller.observePlayback(PlayerFact.Status("Ended"))
        controller.playEpisode(card(17))
        val sixteen = settled().filter { it.episode == 16L }
        assertTrue(sixteen.isNotEmpty())
        assertTrue(sixteen.all { it.ended })
    }

    @Test fun leavingDuringTheEndCreditsCountsAsWatched() = scenario {
        play(16, segments = listOf(TvSkipRange(1_200_000, DURATION, TvSkipKind.Credits)))
        at(1_250_000)
        controller.closePlayer()
        assertTrue(settled().single().ended)
    }

    @Test fun leavingBeforeTheEndCreditsStartStaysInProgress() = scenario {
        play(16, segments = listOf(TvSkipRange(1_270_000, DURATION, TvSkipKind.Credits)))
        at(1_250_000)
        controller.closePlayer()
        val write = settled().single()
        assertFalse(write.ended)
        assertEquals(1_250_000L, write.position)
    }

    @Test fun leavingAtFinishedThresholdWithoutSegmentsCountsAsWatched() = scenario {
        play(16)
        at(1_287_957)
        controller.closePlayer()
        assertTrue(settled().single().ended)
    }

    @Test fun leavingBelowFinishedThresholdWithoutSegmentsStaysInProgress() = scenario {
        play(16)
        at(1_287_956)
        controller.closePlayer()
        val write = settled().single()
        assertFalse(write.ended)
        assertEquals(1_287_956L, write.position)
    }

    @Test fun leavingMidwayWithoutSegmentsStaysInProgress() = scenario {
        play(16)
        at(STALE)
        controller.closePlayer()
        assertFalse(settled().single().ended)
    }

    private companion object {
        const val DURATION = 1_431_063L
        const val STALE = 833_467L
        const val RETRIES = 120_000L
        fun homeWith(card: Card) = HomeSnapshot(Scope("viptv:remote", "account", "1", 1), 1, rows = listOf(HomeRow(id = "continue",
            title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(card))), complete = true)
        fun card(episode: Long) = FakeDownloads.episode(1, episode, series = "tt28534254").let { it.copy(identity = it.identity.copy(id = "tt28534254:1:$episode", episode = it.identity.episode!!.copy(order = "aired"))) }
    }
}
