package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

class BackToSourceListTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:7", title = "Movie", badges = emptyList())
    private val plain = SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720)
    private val best = SourceCandidate("best", "addon:best", "Best", quality_height = 2160)
    private val cast = SourceCandidate("cast", "addon:cast", "Cast", quality_height = 1080)
    private val rows = listOf(plain, best)

    private class MemoryFiles : DownloadFiles {
        private val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private class Device(fixture: LocalSetupFixture) : LocalConnection by fixture.local {
        var calls = 0
        @Volatile var onSources: suspend (Int, (SourcesOutcome) -> Unit) -> SourcesOutcome = { _, publish -> SourcesOutcome(emptyList()).also(publish) }
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            val call = ++calls
            return onSources(call, publish)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private fun flow(downloads: ((LocalSetupFixture) -> DownloadEngine)? = null, block: suspend (ApplicationController, Device) -> Unit) = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val device = Device(fixture)
        val engine = downloads?.invoke(fixture)
        val controller = if (engine == null) fixture.controller { device }
            else ApplicationController(fixture.scope, fixture.store, localFactory = { device }, downloads = engine)
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try { block(controller, device) } finally { fixture.close(controller) }
    }

    private suspend fun ApplicationController.playFromPicker(source: SourceCandidate) {
        chooseSource(movie)
        awaitState(what = "the source list") {
            state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.id == source.id } }
        }
        playSource(state.value.sources.first { it.id == source.id })
        awaitState(what = "playback from the picker") {
            state.value.run { screen == Screen.Player && playback != null && playerReturn == Screen.Sources }
        }
        settleJob()
    }

    private suspend fun ApplicationController.settleJob() {
        while (true) {
            val job = job ?: return
            job.join()
            if (this.job === job) return
        }
    }

    private suspend fun ApplicationController.castHere(source: SourceCandidate) {
        ApplicationCastHost(this).playHere(CastTarget(movie, source = source), positionMillis = 0L)
        awaitState(what = "the cast source playing here") {
            state.value.run { screen == Screen.Player && playback != null && playingSource?.id == source.id }
        }
        settleJob()
    }

    @Test fun playHereAfterCastSearchesOnArrivalAndKeepsTheCastRow() = flow { controller, device ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(plain)
        controller.castHere(cast)
        assertEquals(listOf(cast.id), controller.state.value.sources.map { it.id })
        assertFalse(controller.state.value.sourceListComplete())

        val gate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(plain)))
            gate.await()
            SourcesOutcome(rows).also(publish)
        }
        val callsBefore = device.calls
        controller.closePlayer()
        awaitState(what = "the arrival search publishing rows") {
            controller.state.value.run { screen == Screen.Sources && findingSources && sources.any { it.id == plain.id } }
        }
        val during = controller.state.value
        assertTrue(during.sources.any { it.id == cast.id }, "the kept cast row stays listed while new rows arrive")
        assertNull(during.error)
        assertNull(during.playback)
        assertEquals(callsBefore + 1, device.calls)

        gate.complete(Unit)
        awaitState(what = "the finished arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() }
        }
        assertEquals(setOf(cast.id, plain.id, best.id), controller.state.value.sources.map { it.id }.toSet())
        assertNull(controller.state.value.error)
    }

    @Test fun aPickerClosedWhileItsSearchRunsStillSearchesOnArrivalWithTheRowsItKept() = flow { controller, device ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(plain)
        controller.castHere(cast)
        val pickerGate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(plain)))
            pickerGate.await()
            SourcesOutcome(rows).also(publish)
        }
        controller.chooseAnotherSource()
        awaitState(what = "the in-player search") {
            controller.state.value.run { playerSources && findingSources && sources.any { it.id == plain.id } }
        }
        controller.closePlayerSources()
        assertEquals(setOf(cast.id, plain.id), controller.state.value.sources.map { it.id }.toSet())
        assertFalse(controller.state.value.sourceListComplete())

        val gate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(best)))
            gate.await()
            SourcesOutcome(rows).also(publish)
        }
        val callsBefore = device.calls
        controller.closePlayer()
        awaitState(what = "the arrival search after the closed picker") {
            controller.state.value.run { screen == Screen.Sources && findingSources && sources.any { it.id == best.id } }
        }
        val during = controller.state.value
        assertEquals(setOf(cast.id, plain.id, best.id), during.sources.map { it.id }.toSet(), "kept rows stay while new rows arrive")
        assertEquals(callsBefore + 1, device.calls)

        gate.complete(Unit)
        awaitState(what = "the finished arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() }
        }
        assertEquals(setOf(cast.id, plain.id, best.id), controller.state.value.sources.map { it.id }.toSet())
    }


    @Test fun aBestMatchDownloadStartedBeforeTheSearchFinishedSearchesOnArrival() {
        val files = MemoryFiles()
        val record = DownloadRecord(id = downloadId("owner", movie), profileId = "owner", card = movie, seriesTitle = "Movie",
            state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.example/movie",
            source = SourceCandidate("saved", "addon:saved", "Saved 1080p", quality_height = 1080), addedAtMillis = 1)
        files.write(record.fileName, ByteArray(10))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        val client = HttpClient(MockEngine { respond("{}") })
        flow(downloads = { fixture ->
            DownloadEngine(files, client, network, fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        }) { controller, device ->
            try {
                controller.mutable.value = controller.state.value.copy(
                    preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
                controller.bestMatchGraceMillis = 100
                val discoveryGate = CompletableDeferred<Unit>()
                device.onSources = { _, publish ->
                    discoveryGate.await()
                    SourcesOutcome(rows).also(publish)
                }
                controller.playTitle(movie)
                awaitState(what = "the instant best match copy playing") {
                    controller.state.value.run { screen == Screen.Player && playback != null && playingSource?.id == "saved" }
                }
                assertEquals(Screen.Sources, controller.state.value.playerReturn)
                assertEquals(listOf("saved"), controller.state.value.sources.map { it.id })
                assertFalse(controller.state.value.sourceListComplete())

                device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
                val callsBefore = device.calls
                discoveryGate.complete(Unit)
                controller.closePlayer()
                awaitState(what = "the arrival search after the best match copy") {
                    controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.id == best.id } }
                }
                assertEquals(setOf("saved", plain.id, best.id), controller.state.value.sources.map { it.id }.toSet())
                assertNull(controller.state.value.error)
                assertEquals(callsBefore + 1, device.calls)
            } finally { client.close() }
        }
    }

    @Test fun offlineKeepsTheKnownRowsAndReportsNoFailure() {
        val network = MutableStateFlow(DownloadNetwork.None)
        val client = HttpClient(MockEngine { respond("{}") })
        flow(downloads = { fixture ->
            DownloadEngine(MemoryFiles(), client, network, fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        }) { controller, device ->
            try {
                device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
                controller.playFromPicker(plain)
                controller.castHere(cast)
                val callsBefore = device.calls
                controller.closePlayer()
                awaitState(what = "the source page after Back") { controller.state.value.screen == Screen.Sources }
                assertHolds(300.milliseconds, "no offline search") { device.calls == callsBefore }
                val state = controller.state.value
                assertEquals(listOf(cast.id), state.sources.map { it.id }, "the known rows stay offline")
                assertNull(state.error, "offline reports no failure")
                assertFalse(state.findingSources)
                assertNull(state.playback)
            } finally { client.close() }
        }
    }

    @Test fun aCompleteListOpensWithoutANewSearch() = flow { controller, device ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(plain)
        val callsBefore = device.calls
        controller.closePlayer()
        awaitState(what = "the source page after Back") { controller.state.value.screen == Screen.Sources }
        assertHolds(300.milliseconds, "no new search for a complete list") { device.calls == callsBefore }
        assertTrue(controller.state.value.sourceListComplete())
        assertEquals(setOf(plain.id, best.id), controller.state.value.sources.map { it.id }.toSet())
    }
}
