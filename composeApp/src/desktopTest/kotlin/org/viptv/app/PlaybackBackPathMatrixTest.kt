package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

@TestTimeout(180)
class PlaybackBackPathMatrixTest {
    private val parent = Card(MediaIdentity("parent", "series", emptyList()), provider_id = "addon:7", title = "Series", badges = emptyList())
    private fun episode(number: Long) = parent.copy(identity = MediaIdentity("episode-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = parent.identity, title = "Episode $number")
    private val rows = listOf(SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720),
        SourceCandidate("best", "addon:best", "Best", quality_height = 2160))
    private val details = DetailSnapshot(parent, episodes = (1L..5L).map(::episode))

    enum class Kind { Stream, Download }

    private class Platform(val name: String, val back: (ApplicationController) -> Unit)

    private val platforms = listOf(
        Platform("phone, tablet and Android TV system Back") { it.navigateSystemBack() },
        Platform("desktop and web back control") { it.navigateBack() },
    )

    private class Device(fixture: LocalSetupFixture, private val rows: List<SourceCandidate>, private val details: DetailSnapshot) : LocalConnection by fixture.local {
        override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot = details
        override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int): DetailSnapshot = details
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            publish(SourcesOutcome(rows))
            return SourcesOutcome(rows)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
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

    private fun downloaded(card: Card) = DownloadRecord(id = downloadId("owner", card), profileId = "owner", card = card, seriesTitle = "Series",
        state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.example/${card.identity.id}",
        source = SourceCandidate("saved-${card.identity.id}", "addon:saved", "Saved 1080p", quality_height = 1080), addedAtMillis = 1)

    private var pickerShown = false
    private lateinit var clock: ControllerClock

    private fun afterBestMatch(origin: Screen) = if (pickerShown) withPicker + origin else listOf(Screen.Details, origin)

    private class Start(val origin: Screen, val selection: String = "ask", val withDetails: Boolean = false)

    private fun flow(kind: Kind, start: Start, block: (ApplicationController) -> Unit) {
        val fixture = LocalSetupFixture()
        clock = fixture.clock
        val device = Device(fixture, rows, details)
        val files = MemoryFiles()
        val records = if (kind == Kind.Download) (1L..5L).map { downloaded(episode(it)) } else emptyList()
        records.forEach { files.write(it.fileName, ByteArray(10)) }
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
        val client = HttpClient(MockEngine { respond("{}") })
        val engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), fixture.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = fixture.controller(downloads = engine) { device }
        controller.local = device
        controller.bestMatchGraceMillis = if (kind == Kind.Download) 300 else 60_000
        controller.mutable.value = ApplicationState(screen = if (start.withDetails) Screen.Details else start.origin, selectedProfile = "owner", localMode = true,
            detail = details.takeIf { start.withDetails }, detailReturnScreen = start.origin,
            navBack = if (start.withDetails && start.origin != Screen.Home) listOf(BackEntry(start.origin)) else emptyList(),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = start.selection)))
        pickerShown = false
        val picker = CoroutineScope(Dispatchers.Unconfined).launch { controller.state.collect { if (it.screen == Screen.Sources) pickerShown = true } }
        try { block(controller) } finally { picker.cancel(); fixture.close(controller); client.close() }
    }

    private fun ApplicationController.playing(): ApplicationState {
        clock.until(what = "a finished job") { job?.isCompleted != false }
        clock.until { state.value.playback != null && state.value.screen == Screen.Player }
        return state.value
    }

    private fun ApplicationController.pick(source: SourceCandidate) {
        clock.until { state.value.sources.any { it.id == source.id } }
        playSource(source)
    }

    private fun ApplicationController.startsByItselfFromThePicker(why: String): ApplicationState {
        clock.until { state.value.screen == Screen.Sources }
        assertEquals(Screen.Sources, state.value.screen, "$why: the source selection shows first")
        assertNull(state.value.playback, "$why: the downloaded copy waits for the grace")
        clock.until { state.value.playback != null && state.value.screen == Screen.Player }
        val playing = state.value
        assertTrue(playing.playback!!.uri.startsWith("file://"), "$why: the downloaded copy plays")
        return playing
    }

    private fun ApplicationController.walk(platform: Platform, path: List<Screen>, why: String) {
        for ((step, expected) in path.withIndex()) {
            val before = state.value.screen
            clock.act { platform.back(this) }
            val now = state.value
            assertEquals(expected, now.screen, "$why, ${platform.name}: Back ${step + 1} from $before")
            if (expected == Screen.Details) {
                assertEquals("parent", now.detail?.item?.identity?.id, "$why: Details is the playing episode's title")
                assertTrue(now.detail!!.episodes.isNotEmpty(), "$why: Details shows its episode list")
            }
        }
        assertBackNeverStalls(this, why)
    }

    private fun ApplicationController.detailsLoaded() =
        clock.until { state.value.let { now -> now.sourceTitle?.let { now.detail?.ownsCard(it) } == true } }

    private fun matrix(name: String, start: Start, kinds: List<Kind> = Kind.entries, play: ApplicationController.(Kind) -> List<Screen>) {
        for (kind in kinds) for (platform in platforms) flow(kind, start) { c ->
            val path = c.play(kind)
            c.detailsLoaded()
            c.walk(platform, path, "$name × $kind")
        }
    }

    private val withPicker = listOf(Screen.Sources, Screen.Details)

    @Test fun continueWatchingFromHome() = matrix("Continue Watching", Start(Screen.Home)) { kind ->
        playTitle(episode(1))
        if (kind == Kind.Download) startsByItselfFromThePicker("Continue Watching") else { pick(rows.first()); playing() }
        withPicker + Screen.Home
    }

    @Test fun continueWatchingFromItsOwnPage() = matrix("Continue Watching page", Start(Screen.ContinueWatching)) { kind ->
        playTitle(episode(1))
        if (kind == Kind.Download) startsByItselfFromThePicker("Continue Watching page") else { pick(rows.first()); playing() }
        withPicker + Screen.ContinueWatching
    }

    @Test fun aFinishedContinueWatchingCard() = matrix("finished Continue Watching card", Start(Screen.Home)) { kind ->
        continueTitle(episode(1).copy(badges = listOf("Watched")))
        if (kind == Kind.Download) startsByItselfFromThePicker("finished card") else { pick(rows.first()); playing() }
        assertEquals(episode(2).identity, state.value.sourceTitle?.identity, "the episode after the finished one plays")
        withPicker + Screen.Home
    }

    @Test fun detailsPlay() = matrix("Details Play", Start(Screen.Home, withDetails = true)) { kind ->
        playTitle(episode(1))
        if (kind == Kind.Download) startsByItselfFromThePicker("Details Play") else { pick(rows.first()); playing() }
        withPicker + Screen.Home
    }

    @Test fun episodePick() = matrix("episode pick", Start(Screen.Search, withDetails = true)) { kind ->
        playEpisode(episode(3))
        if (kind == Kind.Download) startsByItselfFromThePicker("episode pick") else { pick(rows.first()); playing() }
        withPicker + Screen.Search
    }

    @Test fun bestMatch() = matrix("best match", Start(Screen.Home, selection = "best")) { kind ->
        playTitle(episode(1))
        if (kind == Kind.Download) { startsByItselfFromThePicker("best match"); withPicker + Screen.Home }
        else { playing(); afterBestMatch(Screen.Home) }
    }

    @Test fun bestMatchFromDetails() = matrix("best match from Details", Start(Screen.Library, selection = "best", withDetails = true)) { kind ->
        playTitle(episode(2))
        if (kind == Kind.Download) { startsByItselfFromThePicker("best match from Details"); withPicker + Screen.Library }
        else { playing(); afterBestMatch(Screen.Library) }
    }

    @Test fun detailsPlayWhileThePreviewStillSearches() {
        for (selection in listOf("ask", "best")) matrix("Details Play during the preview, $selection",
            Start(Screen.Search, selection = selection, withDetails = true), kinds = listOf(Kind.Stream)) {
            clock.act { previewDetailSources(episode(1)) }
            assertEquals(false, state.value.detailSourcePreview?.settled)
            playTitle(episode(1))
            if (selection == "ask") pick(rows.first())
            playing()
            if (selection == "ask") withPicker + Screen.Search else afterBestMatch(Screen.Search)
        }
    }

    @Test fun rememberedSource() = matrix("remembered source", Start(Screen.Home)) { kind ->
        sourceMemory.remember("owner", episode(1), rows.first())
        playTitle(episode(1))
        if (kind == Kind.Download) { startsByItselfFromThePicker("remembered source"); withPicker + Screen.Home }
        else { playing(); listOf(Screen.Details, Screen.Home) }
    }

    @Test fun theNextEpisode() = matrix("next episode", Start(Screen.Home, selection = "best", withDetails = true)) { kind ->
        playTitle(episode(1))
        if (kind == Kind.Download) startsByItselfFromThePicker("first episode") else playing()
        pickerShown = false
        val first = state.value.playback
        playEpisode(episode(2))
        val next = playing()
        assertNotSame(first, next.playback)
        assertEquals("episode-2", next.sourceTitle?.identity?.id)
        if (kind == Kind.Download) assertTrue(next.playback!!.uri.startsWith("file://"), "the next episode's downloaded copy plays")
        afterBestMatch(Screen.Home)
    }

    @Test fun backDuringTheNextEpisodeHandoffMovesOneLevel() {
        for (dispatches in 0..6) for (platform in platforms) flow(Kind.Download, Start(Screen.Home, selection = "best", withDetails = true)) { c ->
            val why = "Back after $dispatches dispatches of the next episode's handoff, ${platform.name}"
            clock.act { c.playTitle(episode(1)) }
            c.startsByItselfFromThePicker(why)
            c.detailsLoaded()
            clock.act {
                val first = c.state.value.playback
                c.playEpisode(episode(2))
                if (dispatches == 0) assertSame(first, c.state.value.playback, "$why: Back lands before the next episode opens")
                repeat(dispatches) { yield() }
                platform.back(c)
            }
            assertEquals(Screen.Details, c.state.value.screen, "$why: Back 1 leaves the player")
            clock.holds(400.milliseconds, "$why: the handoff never reopens the player") { c.state.value.screen == Screen.Details }
            clock.act { platform.back(c) }
            assertEquals(Screen.Home, c.state.value.screen, "$why: Back 2 returns to the origin")
        }
    }

    @Test fun backClosesThePickerOverThePlayerFirst() {
        for (kind in Kind.entries) for (platform in platforms) flow(kind, Start(Screen.Home)) { c ->
            val why = "picker over the player × $kind, ${platform.name}"
            c.playTitle(episode(1))
            val playing = if (kind == Kind.Download) c.startsByItselfFromThePicker(why) else { c.pick(rows.first()); c.playing() }
            c.detailsLoaded()
            clock.act { c.chooseAnotherSource() }
            assertTrue(c.state.value.playerSources, "$why: the picker opens over the player")
            clock.act { platform.back(c) }
            val closed = c.state.value
            assertFalse(closed.playerSources, "$why: Back closes only the picker")
            assertEquals(Screen.Player, closed.screen, "$why: Back stays on the player")
            assertEquals(playing.playback, closed.playback, "$why: playback keeps going")
            c.walk(platform, withPicker + Screen.Home, why)
        }
    }

    @Test fun downloadsPage() = matrix("Downloads page", Start(Screen.Downloads), kinds = listOf(Kind.Download)) {
        playDownload(downloadId("owner", episode(2)))
        playing()
        listOf(Screen.Details, Screen.Downloads)
    }

    @Test fun downloadsPageAfterVisitingTheTitleElsewhere() = matrix("Downloads page after the title's Details from the library",
        Start(Screen.Library, withDetails = true), kinds = listOf(Kind.Download)) {
        clock.act { navigateBack() }
        assertEquals(Screen.Library, state.value.screen)
        clock.act { navigate(Screen.Downloads) }
        playDownload(downloadId("owner", episode(2)))
        playing()
        listOf(Screen.Details, Screen.Downloads)
    }

    @Test fun castReturn() = matrix("cast return", Start(Screen.Home), kinds = listOf(Kind.Stream)) {
        clock.act { ApplicationCastHost(this).playHere(CastTarget(episode(1), source = rows.last()), positionMillis = 0L) }
        playing()
        listOf(Screen.Details, Screen.Home)
    }

    @Test fun backFromThePickerDuringTheGraceStartsNothing() = flow(Kind.Download, Start(Screen.Home)) { c ->
        clock.act { c.playTitle(episode(1)) }
        assertEquals(Screen.Sources, c.state.value.screen)
        clock.act { c.navigateBack() }
        assertNotEquals(Screen.Sources, c.state.value.screen)
        clock.pass(600.milliseconds)
        assertNull(c.state.value.playback, "Back during the grace cancels the start")
    }

    @Test fun thePickerAfterTheDownloadListsTheDownloadedCopy() = flow(Kind.Download, Start(Screen.Home)) { c ->
        c.playTitle(episode(1))
        c.startsByItselfFromThePicker("Continue Watching")
        clock.act { c.navigateBack() }
        assertEquals(Screen.Sources, c.state.value.screen)
        clock.until { c.state.value.downloadedSources.isNotEmpty() }
        assertEquals(downloadId("owner", episode(1)), c.state.value.downloadedSources.values.single())
        clock.pass(600.milliseconds)
        assertEquals(Screen.Sources, c.state.value.screen, "returning to the picker never starts the copy again")
    }

    private fun assertBackNeverStalls(c: ApplicationController, why: String) {
        repeat(6) {
            val before = c.state.value
            if (!before.canNavigateBack()) return
            clock.act { c.navigateBack() }
            val after = c.state.value
            assertTrue(after.screen != before.screen || after.detail != before.detail || after.navBack != before.navBack,
                "$why: Back did nothing on ${before.screen}")
        }
    }
}
