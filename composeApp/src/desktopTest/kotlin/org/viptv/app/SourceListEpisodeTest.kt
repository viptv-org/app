package org.viptv.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.features.details.detailResume
import org.viptv.app.features.details.heroEpisode
import org.viptv.app.features.details.heroPlayLabel
import org.viptv.app.features.sources.sourceHeading
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

@TestTimeout(240)
class SourceListEpisodeTest {
    private val series = Card(MediaIdentity("series", "series", emptyList()), provider_id = "addon:7", title = "Series", badges = emptyList())
    private fun episode(number: Long, progress: Double? = null, releasedAt: Long = 1_000L) = series.copy(
        identity = MediaIdentity("episode-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity, title = "Episode $number", progress = progress, released_at_millis = releasedAt)

    private val e10 = episode(10, progress = 1.0)
    private val e11 = episode(11, progress = 0.89)
    private val e12 = episode(12, releasedAt = Long.MAX_VALUE / 2)
    private val detail = DetailSnapshot(series, episodes = listOf(episode(9, progress = 1.0), e10, e11, e12))
    private fun detailDue(due: Long) = if (due == 11L) detail
        else detail.copy(episodes = listOf(episode(9, progress = 1.0), episode(10, progress = 0.4), episode(11), e12))

    private fun number(card: Card?) = card?.identity?.episode?.episode
    private fun number(source: SourceCandidate) = source.id.substringAfter("e").substringBefore("-").toLong()
    private fun rows(number: Long) = listOf(SourceCandidate("e$number-plain", "addon:plain", "Plain", quality_height = 720),
        SourceCandidate("e$number-best", "addon:best", "Best", quality_height = 2160))

    private class MemoryFiles : DownloadFiles {
        private val stored = ConcurrentHashMap<String, ByteArray>()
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

    private fun downloaded(card: Card) = DownloadRecord(id = downloadId("owner", card), profileId = "owner", card = card, seriesTitle = "Series",
        state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.example/${card.identity.id}",
        source = SourceCandidate("e${number(card)}-saved", "addon:saved", "Saved 1080p", quality_height = 1080), addedAtMillis = 1)

    private inner class Device(fixture: LocalSetupFixture, private val opening: DetailSnapshot) : LocalConnection by fixture.local {
        private val watched = ConcurrentHashMap<Long, Double>()
        val searched = EngineRequests<Long>()
        val opened = EngineRequests<Long>()
        val saved = EngineRequests<Pair<Long, Long>>()
        val held = ConcurrentHashMap<Long, CompletableDeferred<Unit>>()
        @Volatile var saving: CompletableDeferred<Unit>? = null
        override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot =
            opening.copy(episodes = opening.episodes.map { it.copy(progress = watched[number(it)] ?: it.progress) })
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            val number = requireNotNull(number(card)) { "A series was searched without an episode" }
            searched += number
            held[number]?.await()
            return SourcesOutcome(rows(number)).also(publish)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput {
            opened += number(SourceCandidate(id, "", ""))
            return PlaybackInput(id, "https://media.example/$id.mp4", profileId = "owner")
        }
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
            val file = if (input.downloadId() == null) number(SourceCandidate(input.id, "", "")) else input.downloadId()!!.substringAfter("episode-").takeWhile(Char::isDigit).toLong()
            saved += file to requireNotNull(number(card))
            durationMillis?.let { watched[requireNotNull(number(card))] = positionMillis.toDouble() / it }
            saving?.await()
        }
    }

    private object NoOwner : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("The observer never reads its owner")
    }

    private inner class Run(val controller: ApplicationController, val device: Device, val clock: ControllerClock) {
        val state get() = controller.state.value
        val e10 get() = card(10)
        val e11 get() = card(11)
        private fun card(episode: Long) = requireNotNull(state.detail).episodes.first { number(it) == episode }

        fun mountDetails() {
            val shown = state.detail ?: return
            controller.previewDetailSources(detailResume(shown, emptyList()).heroEpisode(shown) ?: shown.item)
        }

        fun previewSettles() = clock.until(what = "the Details source preview") { state.detailSourcePreview?.settled == true }

        fun listSettles(want: Long) {
            clock.until(what = "the source list") { state.screen == Screen.Sources || state.playerSources }
            clock.until(what = "a finished source search for E$want, heading E${number(state.sourceTitle)}, rows ${state.sources.map { it.id }}") {
                !state.findingSources && !state.busy && number(state.sourceTitle) == want && state.sources.any { !it.id.endsWith("-saved") }
            }
        }

        fun play(source: SourceCandidate) {
            clock.until(what = "the row ${source.id}") { state.sources.any { it.id == source.id } }
            controller.playSource(source)
            playing()
        }

        fun playing() {
            clock.until(what = "playback") { state.screen == Screen.Player && state.currentPlayback().input != null }
        }

        fun watchTo(positionMillis: Long) {
            val input = requireNotNull(state.playback)
            controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, 100_000))
            clock.act { controller.saveProgress(completed = false)?.join() }
        }

        fun backTo(screen: Screen) {
            clock.act { controller.navigateBack() }
            assertEquals(screen, state.screen, "Back")
            if (screen == Screen.Details) mountDetails()
        }

        fun e10Plays(settled: Boolean = true, watched: Long = 95_000) {
            if (settled) previewSettles()
            controller.chooseSource(e10)
            listSettles(10)
            play(rows(10).last())
            clock.until(what = "the next episode") { number(state.nextEpisode) == 11L && !state.nextEpisodeLoading }
            watchTo(watched)
        }
    }

    private enum class Copies(val episodes: List<Long>) { None(emptyList()), E10(listOf(10)), E11(listOf(11)), Both(listOf(10, 11)) }

    private fun broken(state: ApplicationState): String? {
        if (state.screen != Screen.Sources && !state.playerSources) return null
        val title = number(state.sourceTitle) ?: return null
        val foreign = state.sources.filter { number(it) != title }
        return if (foreign.isEmpty()) null else "the list headed E$title shows ${foreign.map { it.id }}"
    }

    private fun every(name: String, want: Long = 11, selection: String = "ask", grace: Long = 60_000, copies: List<Copies> = Copies.entries,
        due: List<Long> = listOf(11), path: Run.() -> Unit): List<String> = copies.flatMap { copy -> due.map { copy to it } }.mapNotNull { (copy, first) ->
        val trouble = EngineRequests<String>()
        lateinit var device: Device
        try {
            val fixture = LocalSetupFixture()
            device = Device(fixture, detailDue(first))
            val files = MemoryFiles()
            val records = detail.episodes.filter { number(it) in copy.episodes }.map(::downloaded)
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
            val client = HttpClient(MockEngine { respond("{}") })
            val engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
            val controller = fixture.controller(downloads = engine) { device }
            controller.local = device
            controller.bestMatchGraceMillis = grace
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true, detail = detailDue(first),
                detailReturnScreen = Screen.Home, preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = selection)))
            val watcher = CoroutineScope(Dispatchers.Unconfined).launch { controller.state.collect { state -> broken(state)?.let { trouble += "in passing, $it" } } }
            try {
                val run = Run(controller, device, fixture.clock)
                run.mountDetails()
                run.path()
                run.listSettles(want)
                broken(run.state)?.let { trouble += "in the end, $it" }
                val missing = rows(want).map { it.id } - run.state.sources.map { it.id }.toSet()
                if (missing.isNotEmpty()) trouble += "the list misses $missing"
                val heading = sourceHeading(run.state.sourceTitle, run.state.detail)
                if (heading != "Series · S1 E$want") trouble += "the heading reads $heading"
                val openedBefore = device.opened.size
                val row = run.state.sources.first { !it.id.endsWith("-saved") && it.id != run.state.playingSource?.id }
                if (run.state.playerSources) controller.pickPlayerSource(row) else controller.playSource(row)
                fixture.clock.until(what = "the picked source") { device.opened.size > openedBefore }
                run.playing()
                run.watchTo(50_000)
                if (device.opened.last() != want) trouble += "the pick plays E${device.opened.last()}"
            } finally { watcher.cancel(); fixture.close(controller); client.close() }
        } catch (failure: Throwable) { trouble += "${failure.message}" }
        device.saved.filter { (file, title) -> file != title }.distinct().forEach { (file, title) -> trouble += "progress of E$file's file is saved on E$title" }
        if (trouble.isEmpty()) null else "$name, Details opened at E$first, downloads ${copy.name}: searched ${device.searched.map { "E$it" }}; " + trouble.distinct().joinToString("; ")
    }

    private fun verify(vararg results: List<String>) {
        val wrong = results.toList().flatten()
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n", prefix = "${wrong.size} ways into the source list go wrong:\n"))
    }

    @Test fun openedFromDetails() = verify(
        every("the episode row") { controller.chooseSource(e11) },
        every("the source summary") { previewSettles(); controller.chooseSource(e11) },
        every("Play or Resume") { controller.playTitle(e11) },
        every("Play on the series") { previewSettles(); controller.playTitle(series) },
        every("Choose source for a download") { controller.chooseDownloadSource(e11); listSettles(11); backTo(Screen.Details); controller.chooseSource(e11) },
        every("the row, after E10's list", due = listOf(10, 11)) { controller.chooseSource(e10); listSettles(10); backTo(Screen.Details); controller.chooseSource(e11) },
        every("E10's row while E11's summary loads", want = 10) {
            val gate = CompletableDeferred<Unit>().also { device.held[11] = it }
            clock.until { device.searched.contains(11L) }
            clock.act { controller.chooseSource(e11) }
            clock.act { controller.navigateBack() }
            clock.act { controller.chooseSource(e10) }
            listSettles(10)
            clock.act { gate.complete(Unit) }
            previewSettles()
        },
    )

    @Test fun openedFromThePlayer() = verify(
        every("Back from the player") { controller.chooseSource(e11); play(rows(11).last()); backTo(Screen.Sources) },
        every("another source during playback") { controller.chooseSource(e11); play(rows(11).last()); controller.chooseAnotherSource() },
        every("the row, after E10 played", due = listOf(10, 11)) { e10Plays(); backTo(Screen.Sources); backTo(Screen.Details); controller.chooseSource(e11) },
    )

    @Test fun openedAfterTheNextEpisodeStarts() = verify(
        every("the row, after E10 ran into E11", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            e10Plays(); controller.playEpisode(e11); playing(); watchTo(30_000); backTo(Screen.Details); previewSettles(); controller.chooseSource(e11)
        },
        every("the row, after E10 was tapped while its summary loaded", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            e10Plays(settled = false); controller.playEpisode(e11); playing(); watchTo(30_000); backTo(Screen.Details); previewSettles(); controller.chooseSource(e11)
        },
        every("Resume, after E10 ran into E11", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            e10Plays(); controller.playEpisode(e11); playing(); watchTo(30_000); backTo(Screen.Details); previewSettles(); controller.playTitle(e11)
        },
        every("another source, after E10 ran into E11", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            e10Plays(); controller.playEpisode(e11); playing(); controller.chooseAnotherSource()
        },
        every("the list E10's end opens", copies = listOf(Copies.None, Copies.E10), due = listOf(10, 11)) { e10Plays(); controller.playEpisode(e11) },
        every("the row, after a best match ran into E11", selection = "best", due = listOf(10, 11)) {
            e10Plays(); controller.playEpisode(e11); playing(); backTo(Screen.Details); previewSettles(); controller.chooseSource(e11)
        },
        every("the row, after a prepared E11", selection = "best", copies = listOf(Copies.None, Copies.E10), due = listOf(10, 11)) {
            e10Plays()
            controller.maintainNextEpisodePreparation(95_000, 100_000)
            clock.until(what = "the prepared episode") { state.nextEpisodePreparation?.status == NextEpisodePreparationStatus.Ready }
            controller.playEpisode(e11); playing(); backTo(Screen.Details); previewSettles(); controller.chooseSource(e11)
        },
        every("the row, after E11 replays into E10's copy", want = 10, copies = listOf(Copies.E10, Copies.Both)) {
            controller.chooseSource(e11); play(rows(11).last()); controller.playEpisode(e10); playing(); backTo(Screen.Details); controller.chooseSource(e10)
        },
    )

    @Test fun openedAfterADownloadOrCastPlays() = verify(
        every("another source over E11's copy, after E10's list", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            controller.chooseSource(e10); listSettles(10); backTo(Screen.Details)
            controller.playDownload(downloadId("owner", e11)); playing(); controller.chooseAnotherSource()
        },
        every("the row, after E11's copy played over E10's list", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            controller.chooseSource(e10); listSettles(10); backTo(Screen.Details)
            controller.playDownload(downloadId("owner", e11)); playing(); backTo(Screen.Details); previewSettles(); controller.chooseSource(e11)
        },
        every("another source, after E10's pinned copy ran into E11", grace = 300, copies = listOf(Copies.Both), due = listOf(10, 11)) {
            controller.playTitle(e10); playing()
            controller.playEpisode(e11); clock.until { number(state.sourceTitle) == 11L }; playing(); controller.chooseAnotherSource()
        },
        every("Back from E11's copy started by its list", grace = 300, copies = listOf(Copies.E11, Copies.Both)) {
            controller.playTitle(e11); playing(); backTo(Screen.Sources)
        },
        every("the row, after a cast came back to E11", due = listOf(10, 11)) {
            controller.chooseSource(e10); listSettles(10); backTo(Screen.Details)
            clock.act { ApplicationCastHost(controller).playHere(CastTarget(e11, source = rows(11).last()), positionMillis = 0L) }
            playing(); backTo(Screen.Details); previewSettles(); controller.chooseSource(e11)
        },
    )

    private fun whileE11Starts(name: String, watched: Long, last: Run.(PlaybackInput) -> Unit) =
        every("$name at ${watched / 1_000} % of E10, while E11 starts", copies = listOf(Copies.E11, Copies.Both), due = listOf(10, 11)) {
            e10Plays(watched = watched)
            val ending = requireNotNull(state.playback)
            val gate = CompletableDeferred<Unit>().also { device.saving = it }
            controller.playEpisode(e11)
            assertSame(ending, state.playback, "E10's player is still up")
            last(ending)
            gate.complete(Unit)
            playing()
            controller.chooseAnotherSource()
        }

    @Test fun progressStaysOnTheEpisodeWhoseSourcePlays() = verify(*listOf(40_000L, 95_000L).flatMap { watched ->
        listOf(
            whileE11Starts("the player's last report", watched) { ending ->
                controller.observePlaybackFor(ending, PlayerFact.Progress(watched + 1_000, 100_000))
                controller.saveProgress(completed = false)
            },
            whileE11Starts("leaving the app", watched) { controller.foregroundObserver().onStateChanged(NoOwner, Lifecycle.Event.ON_STOP) },
        )
    }.toTypedArray())

    @Test fun anotherSourceSearchesAfterADownloadPlaysOfflineThenOnline() {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val device = Device(fixture, detailDue(11))
        val files = MemoryFiles()
        val records = listOf(downloaded(e11))
        records.forEach { files.write(it.fileName, ByteArray(10)) }
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
        val network = MutableStateFlow(DownloadNetwork.None)
        val client = HttpClient(MockEngine { respond("{}") })
        val engine = DownloadEngine(files, client, network, fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = fixture.controller(downloads = engine) { device }
        controller.local = device
        controller.bestMatchGraceMillis = 100
        controller.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = "owner", localMode = true,
            detail = detailDue(11), detailReturnScreen = Screen.Home, preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try {
            controller.playTitle(e11)
            clock.until(what = "the offline copy playing") { controller.state.value.run { screen == Screen.Player && playback != null } }
            val playing = requireNotNull(controller.state.value.playback)
            assertEquals("e11-saved", controller.state.value.playingSource?.id)
            assertEquals(emptyList(), device.searched.snapshot())
            network.value = DownloadNetwork.Unmetered
            controller.chooseAnotherSource()
            clock.until(what = "the source list after going online") {
                controller.state.value.run { !findingSources && sourceListOwner?.complete == true && sources.any { it.id == "e11-best" } }
            }
            val listed = controller.state.value
            assertEquals(setOf("e11-saved", "e11-best", "e11-plain"), listed.sources.map { it.id }.toSet())
            assertEquals("e11-saved", listed.playingSource?.id)
            assertTrue("e11-saved" in listed.sources.map { it.id }, "the playing copy stays listed")
            assertSame(playing, listed.playback, "playback continues while the list searches")
            assertEquals(listOf(11L), device.searched.snapshot())
            controller.closePlayerSources()
            controller.chooseAnotherSource()
            clock.holds(300.milliseconds, "no new search for a fully searched list") { device.searched.size == 1 }
            assertEquals(Screen.Player, controller.state.value.screen)
        } finally { fixture.close(controller); client.close() }
    }

    @Test fun anotherSourceSearchesAfterAResumeFromContinueWatchingStartsTheDownloadedCopy() {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val device = Device(fixture, detailDue(11))
        val held = CompletableDeferred<Unit>()
        device.held[11] = held
        val files = MemoryFiles()
        val records = listOf(downloaded(e11))
        records.forEach { files.write(it.fileName, ByteArray(10)) }
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
        val client = HttpClient(MockEngine { respond("{}") })
        val engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = fixture.controller(downloads = engine) { device }
        controller.local = device
        controller.bestMatchGraceMillis = 100
        controller.mutable.value = ApplicationState(screen = Screen.ContinueWatching, selectedProfile = "owner", localMode = true,
            detail = detailDue(11), detailReturnScreen = Screen.Home, preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try {
            controller.playTitle(e11)
            clock.until(what = "the resumed downloaded copy") { controller.state.value.run { screen == Screen.Player && playback != null } }
            val playing = requireNotNull(controller.state.value.playback)
            assertEquals("e11-saved", controller.state.value.playingSource?.id)
            assertEquals(listOf("e11-saved"), controller.state.value.sources.map { it.id })
            assertFalse(controller.state.value.sourceListOwner?.complete == true)
            val searchesBefore = device.searched.count { it == 11L }
            held.complete(Unit)
            controller.chooseAnotherSource()
            clock.until(what = "the source search after the downloaded copy") {
                device.searched.count { it == 11L } > searchesBefore && controller.state.value.run { !findingSources && sourceListOwner?.complete == true && sources.any { it.id == "e11-best" } }
            }
            val listed = controller.state.value
            assertEquals(setOf("e11-saved", "e11-best", "e11-plain"), listed.sources.map { it.id }.toSet())
            assertEquals("e11-saved", listed.playingSource?.id)
            assertTrue("e11-saved" in listed.sources.map { it.id }, "the playing copy stays listed")
            assertSame(playing, listed.playback, "playback continues while the list searches")
            assertEquals(searchesBefore + 1, device.searched.count { it == 11L }, "the picker searched the title")
        } finally { fixture.close(controller); client.close() }
    }

    @Test fun anotherSourceSearchesAfterAPreparedNextEpisodeStarts() {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val device = Device(fixture, detailDue(11))
        val files = MemoryFiles()
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(emptyList())))
        val client = HttpClient(MockEngine { respond("{}") })
        val engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = fixture.controller(downloads = engine) { device }
        controller.local = device
        controller.bestMatchGraceMillis = 60_000
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true, detail = detailDue(11),
            detailReturnScreen = Screen.Home, preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
        try {
            val run = Run(controller, device, fixture.clock)
            run.mountDetails()
            with(run) {
                e10Plays()
                controller.maintainNextEpisodePreparation(95_000, 100_000)
                clock.until(what = "the prepared episode") { state.nextEpisodePreparation?.status == NextEpisodePreparationStatus.Ready }
                controller.playEpisode(e11)
                clock.until(what = "the prepared episode playing") { number(state.sourceTitle) == 11L && state.currentPlayback().input != null }
                val playing = requireNotNull(state.playback)
                val playingId = requireNotNull(state.playingSource).id
                assertEquals(rows(11).last().id, playingId)
                assertFalse(state.sourceListOwner?.complete == true, "the prepared list is not a finished search")
                val searchesBefore = device.searched.size
                controller.chooseAnotherSource()
                clock.until(what = "the source search after the prepared episode") {
                    device.searched.size > searchesBefore && !state.findingSources && state.sourceListOwner?.complete == true
                }
                assertEquals(playingId, state.playingSource?.id)
                assertTrue(state.playingSource?.id in state.sources.map { it.id }, "the playing source stays listed")
                assertSame(playing, state.playback, "playback continues while the list searches")
                assertEquals(rows(11).map { it.id }.toSet(), state.sources.map { it.id }.toSet())
                assertEquals(Screen.Player, state.screen)
            }
        } finally { fixture.close(controller); client.close() }
    }

    @Test fun theListNamesItsEpisodeBeforeDetailsLoad() {
        assertEquals("Series · S1 E11", sourceHeading(e11.copy(title = "Series"), null))
        assertEquals("Series · S1 E11", sourceHeading(e11, detail))
        assertEquals("Film", sourceHeading(Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:7", title = "Film", badges = emptyList()), null))
    }

    @Test fun aListKeepsItsRowsOnlyWhileItsTitleStays() {
        val richer = e11.copy(identity = e11.identity.copy(id = "stored-11", ids = listOf(ExternalId("imdb", "tt1")), episode = EpisodeCoordinates("aired", null, 11)))
        val listed = ApplicationState(sourceTitle = e11).withSourceList(e11, rows = rows(11), complete = true)
        assertEquals(rows(11), listed.copy(sourceTitle = richer).keepingOwnSources().sources, "the same episode read again")
        assertEquals(emptyList(), listed.copy(sourceTitle = e10).keepingOwnSources().sources, "another episode")
        assertEquals(emptyList(), listed.copy(sourceTitle = series).keepingOwnSources().sources, "the series itself")
        assertEquals(rows(11), listed.withSourceList(e10, rows = rows(10)).sources, "a late answer for another episode")
    }

    @Test fun theButtonOffersE11WhileE12HasNotAired() {
        val hero = detailResume(detail, emptyList(), nowMillis = FakeDownloads.NOW).heroEpisode(detail)
        assertEquals("Resume S1 E11", heroPlayLabel(hero))
    }
}
