package org.viptv.app

import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val plain = SourceCandidate("plain", "addon:plain", "Plain", detail = "Plain release", quality_height = 720, source_fingerprint = "fp-plain")
    private val best = SourceCandidate("best", "addon:best", "Best", detail = "Best release", quality_height = 2160)
    private val cast = SourceCandidate("cast", "addon:cast", "Cast", detail = "Cast release", quality_height = 1080, source_fingerprint = "fp-cast")
    private val castAgain = cast.copy(detail = "Cast release refreshed", quality_height = 1080)
    private val dead = SourceCandidate("dead", "addon:dead", "Dead", detail = "Dead release", quality_height = 480)
    private val rows = listOf(plain, best)

    private fun release(source: SourceCandidate): String = source.source_fingerprint
        ?: "${source.provider_id}|${source.label}|${source.detail}|${source.presentation?.source_id}|${source.presentation?.size_bytes}"

    private fun releases(sources: List<SourceCandidate>) = sources.map(::release)

    private fun SourceCandidate.sameReleaseAs(other: SourceCandidate): Boolean =
        source_fingerprint != null && source_fingerprint == other.source_fingerprint || sameStream(other)

    private fun noDuplicates(sources: List<SourceCandidate>, why: String) {
        val all = releases(sources)
        assertEquals(all.size, all.toSet().size, "$why: $all")
    }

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
            fun fresh(outcome: SourcesOutcome): SourcesOutcome =
                outcome.copy(candidates = outcome.candidates.map { it.copy(id = "${it.label.replace(' ', '_')}#$call") })
            return fresh(onSources(call) { outcome -> publish(fresh(outcome)) })
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private fun flow(block: (ApplicationController, Device, ControllerClock) -> Unit) {
        val fixture = LocalSetupFixture()
        val device = Device(fixture)
        val controller = fixture.controller { device }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try { block(controller, device, fixture.clock) } finally { fixture.close(controller) }
    }

    private fun ApplicationController.playFromPicker(clock: ControllerClock, source: SourceCandidate) {
        chooseSource(movie)
        clock.until(what = "the source list") {
            state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.label == source.label } }
        }
        playSource(state.value.sources.first { it.label == source.label })
        clock.until(what = "playback from the picker") {
            state.value.run { screen == Screen.Player && playback != null && playerReturn == Screen.Sources }
        }
        settleJob(clock)
    }

    private fun ApplicationController.settleJob(clock: ControllerClock) {
        while (true) {
            val job = job ?: return
            clock.until(what = "the controller's job to finish") { job.isCompleted }
            if (this.job === job) return
        }
    }

    private fun ApplicationController.castHere(clock: ControllerClock, source: SourceCandidate) {
        clock.act { ApplicationCastHost(this@castHere).playHere(CastTarget(movie, source = source), positionMillis = 0L) }
        clock.until(what = "the cast source playing here") {
            state.value.run { screen == Screen.Player && playback != null && playingSource?.let { release(it) } == release(source) }
        }
        settleJob(clock)
    }

    private fun ApplicationController.keptAfterClosedPicker(clock: ControllerClock, device: Device, rows: List<SourceCandidate>): List<SourceCandidate> {
        castHere(clock, this@BackToSourceListTest.cast)
        val pickerGate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(rows))
            pickerGate.await()
            SourcesOutcome(rows).also(publish)
        }
        chooseAnotherSource()
        clock.until(what = "the in-player search") {
            state.value.run { playerSources && findingSources && rows.all { row -> sources.any { it.label == row.label } } }
        }
        closePlayerSources()
        pickerGate.complete(Unit)
        return state.value.sources
    }

    @Test fun playHereAfterCastSearchesOnArrivalAndKeepsTheCastRow() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        controller.castHere(clock, cast)
        assertEquals(listOf(release(cast)), controller.state.value.sources.map(::release))
        assertFalse(controller.state.value.sourceListComplete())

        val gate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(plain)))
            gate.await()
            SourcesOutcome(rows).also(publish)
        }
        val callsBefore = device.calls
        controller.closePlayer()
        clock.until(what = "the arrival search publishing rows") {
            controller.state.value.run { screen == Screen.Sources && findingSources && sources.any { it.label == plain.label } }
        }
        val during = controller.state.value
        assertTrue(during.sources.any { it.sameReleaseAs(cast) }, "the kept cast row stays listed while new rows arrive")
        noDuplicates(during.sources, "during the arrival search")
        assertNull(during.error)
        assertNull(during.playback)
        assertEquals(callsBefore + 1, device.calls)

        gate.complete(Unit)
        clock.until(what = "the finished arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() }
        }
        assertEquals(setOf(release(cast), release(plain), release(best)), controller.state.value.sources.map(::release).toSet())
        noDuplicates(controller.state.value.sources, "after the arrival search")
        assertNull(controller.state.value.error)
    }

    @Test fun aPickerClosedWhileItsSearchRunsStillSearchesOnArrivalWithTheRowsItKept() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val kept = controller.keptAfterClosedPicker(clock, device, rows)
        assertEquals(setOf(release(cast), release(plain), release(best)), kept.map(::release).toSet())
        val oldPlain = kept.first { it.label == plain.label }.id
        val oldBest = kept.first { it.label == best.label }.id
        assertFalse(controller.state.value.sourceListComplete())

        val gate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(best)))
            gate.await()
            SourcesOutcome(rows).also(publish)
        }
        val callsBefore = device.calls
        controller.closePlayer()
        clock.until(what = "the arrival search after the closed picker") {
            controller.state.value.run { screen == Screen.Sources && findingSources && sources.any { it.label == best.label && it.id != oldBest } }
        }
        val during = controller.state.value
        assertEquals(setOf(release(cast), release(plain), release(best)), during.sources.map(::release).toSet(), "kept rows stay while new rows arrive")
        noDuplicates(during.sources, "during the arrival search")
        assertEquals(callsBefore + 1, device.calls)

        gate.complete(Unit)
        clock.until(what = "the finished arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() }
        }
        val listed = controller.state.value.sources
        assertEquals(setOf(release(cast), release(plain), release(best)), listed.map(::release).toSet())
        noDuplicates(listed, "after the arrival search")
        assertNotEquals(oldPlain, listed.first { it.label == plain.label }.id, "the plain row is replaced by its fresh grant")
        assertNotEquals(oldBest, listed.first { it.label == best.label }.id, "the best row is replaced by its fresh grant")
    }

    @Test fun foundAgainReplacesKeptRowsAndDropsDeadRowsWhenTheSearchFinishes() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val kept = controller.keptAfterClosedPicker(clock, device, rows + dead)
        assertEquals(setOf(release(cast), release(plain), release(best), release(dead)), kept.map(::release).toSet())
        assertFalse(controller.state.value.sourceListComplete())

        val gate = CompletableDeferred<Unit>()
        val oldDead = kept.first { it.label == dead.label }.id
        val oldPlain = kept.first { it.label == plain.label }.id
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(plain, castAgain)))
            gate.await()
            SourcesOutcome(listOf(plain, best, castAgain)).also(publish)
        }
        controller.closePlayer()
        clock.until(what = "the arrival search replacing rows") {
            controller.state.value.run { screen == Screen.Sources && findingSources && sources.any { it.label == plain.label && it.id != oldPlain } }
        }
        val during = controller.state.value
        assertEquals(setOf(release(cast), release(plain), release(best), release(dead)), during.sources.map(::release).toSet(), "unmatched kept rows stay while the search runs")
        noDuplicates(during.sources, "during the replacement search")

        gate.complete(Unit)
        clock.until(what = "the finished replacement search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() }
        }
        val listed = controller.state.value.sources
        assertEquals(setOf(release(cast), release(plain), release(best)), listed.map(::release).toSet(), "a dead kept row leaves when the search finishes")
        noDuplicates(listed, "after the replacement search")
        assertTrue(listed.none { it.id == oldDead }, "the dead row is gone")
        assertTrue(listed.any { it.sameReleaseAs(cast) && it.id != cast.id }, "a kept row found again uses its fresh grant")
    }

    @Test fun aFailedArrivalSearchKeepsAllTheRowsItHad() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val kept = controller.keptAfterClosedPicker(clock, device, rows + dead)
        assertEquals(setOf(release(cast), release(plain), release(best), release(dead)), kept.map(::release).toSet())

        val gate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(plain)))
            gate.await()
            throw LocalFailure("Couldn’t load sources.")
        }
        controller.closePlayer()
        clock.until(what = "the arrival search starting") {
            controller.state.value.run { screen == Screen.Sources && findingSources }
        }
        gate.complete(Unit)
        clock.until(what = "the failed arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && error != null }
        }
        val failed = controller.state.value
        assertEquals(setOf(release(cast), release(plain), release(best), release(dead)), failed.sources.map(::release).toSet(), "a failed search keeps every row it had")
        noDuplicates(failed.sources, "after the failed arrival search")
        assertFalse(failed.sourceListComplete())
    }

    @Test fun tryAgainReplacesRowsAndDropsDeadRows() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val kept = controller.keptAfterClosedPicker(clock, device, rows + dead)
        val oldPlain = kept.first { it.label == plain.label }.id

        device.onSources = { _, publish -> throw LocalFailure("Couldn’t load sources.") }
        controller.closePlayer()
        clock.until(what = "the failed arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && error != null }
        }
        assertEquals(setOf(release(cast), release(plain), release(best), release(dead)), controller.state.value.sources.map(::release).toSet())

        val gate = CompletableDeferred<Unit>()
        device.onSources = { _, publish ->
            publish(SourcesOutcome(listOf(plain)))
            gate.await()
            SourcesOutcome(rows).also(publish)
        }
        val callsBefore = device.calls
        controller.retrySources()
        clock.until(what = "Try again replacing rows") {
            controller.state.value.run { screen == Screen.Sources && findingSources && sources.any { it.label == plain.label && it.id != oldPlain } }
        }
        val during = controller.state.value
        assertTrue(during.sources.any { it.sameReleaseAs(cast) }, "the played row stays while Try again runs")
        noDuplicates(during.sources, "during Try again")

        gate.complete(Unit)
        clock.until(what = "Try again finishing") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() }
        }
        val listed = controller.state.value.sources
        assertEquals(setOf(release(cast), release(plain), release(best)), listed.map(::release).toSet(), "Try again does not keep dead rows")
        noDuplicates(listed, "after Try again")
        assertEquals(callsBefore + 1, device.calls)
    }

    @Test fun failedRowMarksFollowTheFreshGrant() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val kept = controller.keptAfterClosedPicker(clock, device, rows)
        val oldBest = kept.first { it.label == best.label }.id
        controller.updateState { it.copy(failedOpens = listOf(oldBest), openFailure = OpenFailure(oldBest, "Couldn’t open it.")) }

        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.chooseAnotherSource()
        clock.until(what = "the in-player search replacing the failed row") {
            controller.state.value.run { playerSources && !findingSources && sourceListComplete() && sources.any { it.label == best.label && it.id != oldBest } }
        }
        val listed = controller.state.value
        val newBest = listed.sources.first { it.label == best.label }.id
        assertNotEquals(oldBest, newBest)
        assertEquals(listOf(newBest), listed.failedOpens, "the failed mark follows the fresh grant")
        assertEquals(newBest, listed.openFailure?.sourceId, "the failure card follows the fresh grant")
        assertTrue(newBest in listed.failedSources())
    }

    @Test fun anArrivalSearchDropsDeadRowsButKeepsFailedMarks() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val kept = controller.keptAfterClosedPicker(clock, device, rows + dead)
        val oldBest = kept.first { it.label == best.label }.id
        controller.updateState { it.copy(failedOpens = listOf(oldBest)) }

        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.closePlayer()
        clock.until(what = "the arrival search") {
            controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.label == best.label && it.id != oldBest } }
        }
        val listed = controller.state.value
        val newBest = listed.sources.first { it.label == best.label }.id
        assertNotEquals(oldBest, newBest)
        assertEquals(listOf(newBest), listed.failedOpens, "the failed mark follows the fresh grant on arrival")
        assertTrue(listed.sources.none { it.label == dead.label }, "the dead row leaves on arrival")
    }

    @Test fun aPlayingRowFoundAgainIsListedOnceInThePlayerPicker() = flow { controller, device, clock ->
        ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
        clock.until(what = "the cast source playing here") {
            controller.state.value.run { screen == Screen.Player && playback != null && playingSource?.id == cast.id }
        }
        controller.settleJob(clock)
        device.onSources = { _, publish -> SourcesOutcome(listOf(plain, best, castAgain)).also(publish) }
        controller.chooseAnotherSource()
        clock.until(what = "the in-player search") {
            controller.state.value.run { playerSources && !findingSources && sourceListComplete() && sources.any { it.label == plain.label } }
        }
        val listed = controller.state.value
        noDuplicates(listed.sources, "in the player picker")
        val playingRow = listed.sources.single { it.sameReleaseAs(cast) }
        assertNotEquals(cast.id, playingRow.id, "the playing row is replaced by its fresh grant")
        assertEquals(release(cast), release(requireNotNull(listed.playingSource)))
    }

    @Test fun aBestMatchDownloadStartedBeforeTheSearchFinishedSearchesOnArrival() {
        val files = MemoryFiles()
        val record = DownloadRecord(id = downloadId("owner", movie), profileId = "owner", card = movie, seriesTitle = "Movie",
            state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.example/movie",
            source = SourceCandidate("saved", "addon:saved", "Saved 1080p", quality_height = 1080), addedAtMillis = 1)
        files.write(record.fileName, ByteArray(10))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        val client = clock.server { respond("{}") }
        val device = Device(fixture)
        val engine = DownloadEngine(files, client, network, fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = fixture.controller(downloads = engine) { device }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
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
            clock.until(what = "the instant best match copy playing") {
                controller.state.value.run { screen == Screen.Player && playback != null && playingSource?.id == "saved" }
            }
            assertEquals(Screen.Sources, controller.state.value.playerReturn)
            assertEquals(listOf("saved"), controller.state.value.sources.map { it.id })
            assertFalse(controller.state.value.sourceListComplete())

            device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
            val callsBefore = device.calls
            discoveryGate.complete(Unit)
            controller.closePlayer()
            clock.until(what = "the arrival search after the best match copy") {
                controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.label == best.label } }
            }
            val listed = controller.state.value.sources
            assertEquals(setOf("saved-1080p", release(plain), release(best)), listed.map { if (it.id == "saved") "saved-1080p" else release(it) }.toSet())
            noDuplicates(listed, "after the best match copy arrival")
            assertNull(controller.state.value.error)
            assertEquals(callsBefore + 1, device.calls)
        } finally { client.close(); fixture.close(controller) }
    }

    @Test fun offlineKeepsTheKnownRowsAndReportsNoFailure() {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val network = MutableStateFlow(DownloadNetwork.None)
        val client = clock.server { respond("{}") }
        val device = Device(fixture)
        val engine = DownloadEngine(MemoryFiles(), client, network, fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = fixture.controller(downloads = engine) { device }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try {
            device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
            controller.playFromPicker(clock, plain)
            controller.castHere(clock, cast)
            val callsBefore = device.calls
            controller.closePlayer()
            clock.until(what = "the source page after Back") { controller.state.value.screen == Screen.Sources }
            clock.holds(300.milliseconds, "no offline search") { device.calls == callsBefore }
            val state = controller.state.value
            assertEquals(listOf(release(cast)), state.sources.map(::release), "the known rows stay offline")
            assertNull(state.error, "offline reports no failure")
            assertFalse(state.findingSources)
            assertNull(state.playback)
        } finally { client.close(); fixture.close(controller) }
    }

    @Test fun aCompleteListOpensWithoutANewSearch() = flow { controller, device, clock ->
        device.onSources = { _, publish -> SourcesOutcome(rows).also(publish) }
        controller.playFromPicker(clock, plain)
        val callsBefore = device.calls
        controller.closePlayer()
        clock.until(what = "the source page after Back") { controller.state.value.screen == Screen.Sources }
        clock.holds(300.milliseconds, "no new search for a complete list") { device.calls == callsBefore }
        assertTrue(controller.state.value.sourceListComplete())
        assertEquals(setOf(release(plain), release(best)), controller.state.value.sources.map(::release).toSet())
        noDuplicates(controller.state.value.sources, "on a complete list")
    }
}
