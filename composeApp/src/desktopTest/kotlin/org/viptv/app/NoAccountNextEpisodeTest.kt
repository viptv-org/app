package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadOwner
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.continueTitle
import org.viptv.app.state.Screen
import org.viptv.app.state.disconnect
import java.io.IOException
import org.viptv.app.state.playDownload
import org.viptv.app.state.playEpisode
import org.viptv.app.state.updateState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NoAccountNextEpisodeTest {
    private val series = MediaIdentity("tt-series", "series", emptyList())
    private val show = Card(series, provider_id = "addon:7", title = "Show", badges = emptyList())
    private val episodes = (1L..3L).map { number ->
        Card(MediaIdentity("tt-series:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
            provider_id = "addon:7", title = "Episode $number", badges = emptyList(), parent_identity = series)
    }
    private val first = episodes[0]
    private val second = episodes[1]
    private val rows = listOf(SourceCandidate("best", "addon:7", "Best", quality_height = 1080),
        SourceCandidate("other", "addon:7", "Other", quality_height = 720))
    private val details = DetailSnapshot(show, episodes = episodes)
    private val seasonSeries = MediaIdentity("tt-season-series", "series", emptyList())
    private val seasonShow = Card(seasonSeries, provider_id = "addon:7", title = "Season Show", badges = emptyList())
    private fun seasonEpisode(season: Long, number: Long) = Card(
        MediaIdentity("tt-season-series:$season:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", season, number)),
        provider_id = "addon:7", title = "Season $season Episode $number", badges = emptyList(), parent_identity = seasonSeries)
    private val seasonEpisodes = listOf(seasonEpisode(1, 1), seasonEpisode(1, 2), seasonEpisode(2, 1))

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun downloadRecord(profile: String, card: Card) = DownloadRecord(downloadId(profile, card), profile, card, seriesTitle = show.title,
        state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/${card.identity.id}",
        addedAtMillis = 1, durationMillis = 1_800_000).copy(subtitlesFetched = true, segments = emptyList())

    private inner class LocalDevice(fixture: LocalSetupFixture, private val snapshot: DetailSnapshot = details,
        @Volatile var detailFailure: Boolean = false, @Volatile var detailHangs: Boolean = false) : LocalConnection by fixture.local {
        val opened = RecordedList<String>()
        val detailCalls = RecordedList<String>()
        override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
            detailCalls += "detail"
            if (detailHangs) awaitCancellation()
            if (detailFailure) throw LocalFailure("The add-on is down.")
            return snapshot
        }
        override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int): DetailSnapshot {
            detailCalls += "page:$offset"
            if (detailHangs) awaitCancellation()
            if (detailFailure) throw LocalFailure("The add-on is down.")
            return snapshot
        }
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            publish(SourcesOutcome(rows))
            return SourcesOutcome(rows)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
            RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
        override suspend fun openSource(id: String): PlaybackInput {
            opened += id
            return PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "default")
        }
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private inner class NoAccountCase(
        network: DownloadNetwork,
        downloaded: Set<Long>,
        episodeList: List<Card> = episodes,
        showCard: Card = show,
        withDetail: Boolean = true,
        detailFailure: Boolean = false,
        detailHangs: Boolean = false,
    ) : AutoCloseable {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val networkFlow = MutableStateFlow(network)
        private val files = MemoryDownloadFiles()
        private val client = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }) { configureTransport() }
        private val snapshot = DetailSnapshot(showCard, episodes = episodeList)
        private val firstCard = episodeList.first()
        private val records = downloaded.map { downloadRecord("default", episodeList[(it - 1).toInt()]) }
        val device = LocalDevice(fixture, snapshot, detailFailure, detailHangs)
        val engine: DownloadEngine
        val controller: ApplicationController

        init {
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records, server = ServerIdentity.Device)))
            engine = DownloadEngine(files, client, networkFlow, fixture.scope, clock = { FakeDownloads.NOW + clock.now.inWholeMilliseconds },
                retryDelays = listOf(10), saveDelayMillis = 10)
            controller = fixture.controller(downloads = engine).also {
                it.local = device
                it.clockMillis = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }
                it.capability = { DeviceCapability() }
                it.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = "default",
                    profiles = listOf(Profile("default", "Me", null)), localMode = true, detail = snapshot.takeIf { withDetail },
                    preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
                engine.open(ServerIdentity.Device, mapOf("default" to DownloadOwner("Me", kids = false)))
            }
            clock.settle()
        }

        fun playFirst() {
            clock.act { controller.playDownload(downloadId("default", firstCard)) }
            clock.until("the first episode plays") { controller.state.value.playback != null && controller.state.value.sourceTitle?.identity == firstCard.identity }
            awaitNext()
        }

        fun playFromContinueWatching() {
            controller.bestMatchGraceMillis = 20
            clock.act { controller.updateState { it.copy(screen = Screen.ContinueWatching) } }
            clock.act { controller.continueTitle(firstCard) }
            clock.until("the continue-watching episode plays") {
                controller.state.value.playback != null && controller.state.value.sourceTitle?.identity == firstCard.identity
            }
            awaitNext()
        }

        fun awaitNext(timeout: kotlin.time.Duration = 10.seconds) {
            clock.until("the next episode lookup", timeout) {
                controller.nextEpisodeJob?.isActive != true && !controller.state.value.nextEpisodeLoading && controller.state.value.nextEpisodeStatus != null
            }
        }

        override fun close() {
            fixture.close(controller)
            client.close()
        }
    }

    private inner class AccountCase(downloaded: Set<Long>, profile: Profile = Profile("12", "Me", null)) : AutoCloseable {
        val clock = ControllerClock()
        private val files = MemoryDownloadFiles()
        private val client = clock.server { throw IOException("connection refused") }
        private val records = downloaded.map { downloadRecord(profile.id, episodes[(it - 1).toInt()]) }
        private val server = ServerIdentity.of("https://watch.example")
        val engine: DownloadEngine
        val controller: ApplicationController

        init {
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records, server = server)))
            engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), clock.scope,
                clock = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = ApplicationController(clock.scope, Store(), downloads = engine).also {
                it.clockMillis = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }
                it.capability = { DeviceCapability() }
                it.connection = RemoteConnection("https://watch.example", Store(), client, browserMode = false)
                it.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = profile.id,
                    profiles = listOf(profile), detail = details, offline = true, backendUnreachableSince = 1,
                    preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
                engine.open(server, mapOf(profile.id to DownloadOwner(profile.name, kids = profile.kids == true)))
            }
            clock.settle()
        }

        fun playFirst() {
            clock.act { controller.playDownload(downloadId(controller.state.value.selectedProfile!!, first)) }
            clock.until("the first episode plays") { controller.state.value.playback != null && controller.state.value.sourceTitle?.identity == first.identity }
            awaitNext()
        }

        fun awaitNext() {
            clock.until("the next episode lookup") {
                controller.nextEpisodeJob?.isActive != true && !controller.state.value.nextEpisodeLoading && controller.state.value.nextEpisodeStatus != null
            }
        }

        override fun close() {
            controller.disconnect()
            clock.close()
            client.close()
        }
    }

    @Test fun withoutAnAccountOnANetworkTheStreamedNextEpisodeIsOffered() {
        NoAccountCase(DownloadNetwork.Unmetered, setOf(1)).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            assertEquals(ContinuationStatus.NEXT, case.controller.state.value.nextEpisodeStatus)
            case.clock.act { case.controller.playEpisode(second) }
            case.clock.until("the streamed next episode plays") {
                val state = case.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback?.id?.startsWith("open-") == true
            }
            assertTrue(case.device.opened.isNotEmpty(), "the local add-on supplied the next episode")
        }
    }

    @Test fun withoutAnAccountOnANetworkADownloadedNextEpisodeIsStillPreferred() {
        NoAccountCase(DownloadNetwork.Unmetered, setOf(1, 2)).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            case.clock.act { case.controller.playEpisode(second) }
            case.clock.until("the downloaded next episode plays") {
                val state = case.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback?.uri?.startsWith("file://") == true
            }
            assertTrue(case.device.opened.isEmpty(), "the downloaded copy did not go to the add-on")
        }
    }

    @Test fun withoutAnAccountAndWithoutANetworkOnlyADownloadedNextEpisodeIsOffered() {
        NoAccountCase(DownloadNetwork.None, setOf(1)).use { case ->
            case.playFirst()
            assertNull(case.controller.state.value.nextEpisode)
            assertEquals(ContinuationStatus.UNAVAILABLE, case.controller.state.value.nextEpisodeStatus)
            val before = case.controller.state.value
            case.clock.act { case.controller.playEpisode(second) }
            assertEquals(OFFLINE_ACTION_REASON, case.controller.state.value.playerNotice?.text)
            assertSame(before.playback, case.controller.state.value.playback)
        }
        NoAccountCase(DownloadNetwork.None, setOf(1, 2)).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            case.clock.act { case.controller.playEpisode(second) }
            case.clock.until("the downloaded next episode plays offline") {
                val state = case.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback?.uri?.startsWith("file://") == true
            }
        }
    }

    @Test fun aDownloadedFarEpisodeDoesNotSkipTheMissingNextEpisodeOnANetwork() {
        NoAccountCase(DownloadNetwork.Unmetered, setOf(1, 3)).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            case.clock.act { case.controller.playEpisode(second) }
            case.clock.until("the streamed middle episode plays") {
                val state = case.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback?.id?.startsWith("open-") == true
            }
        }
    }

    @Test fun aDownloadedNextSeasonDoesNotSkipTheMissingSeasonFinaleOnANetwork() {
        NoAccountCase(DownloadNetwork.Unmetered, setOf(1, 3), episodeList = seasonEpisodes, showCard = seasonShow).use { case ->
            case.playFirst()
            assertEquals(seasonEpisodes[1].identity, case.controller.state.value.nextEpisode?.identity)
        }
    }

    @Test fun fromDownloadsWithNoDetailLoadedTheOwnAddOnFindsTheNextEpisode() {
        NoAccountCase(DownloadNetwork.Unmetered, setOf(1), withDetail = false).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            assertTrue(case.device.detailCalls.any { it.startsWith("page:") }, "the local add-on supplied the series detail")
        }
    }

    @Test fun fromContinueWatchingWithNoDetailLoadedTheOwnAddOnFindsTheNextEpisode() {
        NoAccountCase(DownloadNetwork.Unmetered, setOf(1), withDetail = false).use { case ->
            case.playFromContinueWatching()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            assertTrue(case.device.detailCalls.isNotEmpty(), "the local add-on supplied the series detail")
        }
    }

    @Test fun aFailedOrMissingAddOnLookupFallsBackToADownloadedNextEpisode() {
        for (hangs in listOf(false, true)) {
            NoAccountCase(DownloadNetwork.Unmetered, setOf(1, 2), withDetail = false, detailFailure = !hangs, detailHangs = hangs).use { case ->
                case.clock.act { case.controller.playDownload(downloadId("default", first)) }
                case.clock.until("the first episode plays") {
                    case.controller.state.value.playback != null && case.controller.state.value.sourceTitle?.identity == first.identity
                }
                case.awaitNext(timeout = 20.seconds)
                assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity, "hangs=$hangs")
                assertEquals(ContinuationStatus.NEXT, case.controller.state.value.nextEpisodeStatus, "hangs=$hangs")
            }
        }
    }

    @Test fun withAnAccountAndTheServerUnreachableOnlyADownloadedNextEpisodeIsOffered() {
        AccountCase(setOf(1)).use { case ->
            case.playFirst()
            assertNull(case.controller.state.value.nextEpisode)
            assertEquals(ContinuationStatus.UNAVAILABLE, case.controller.state.value.nextEpisodeStatus)
            val before = case.controller.state.value
            case.clock.act { case.controller.playEpisode(second) }
            assertEquals(OFFLINE_ACTION_REASON, case.controller.state.value.playerNotice?.text)
            assertSame(before.playback, case.controller.state.value.playback)
        }
        AccountCase(setOf(1, 2)).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            case.clock.act { case.controller.playEpisode(second) }
            case.clock.until("the downloaded next episode plays") {
                val state = case.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback?.uri?.startsWith("file://") == true
            }
        }
    }

    @Test fun aKidsProfileWithTheServerUnreachableKeepsTheSameOfflineNextEpisodeBehaviour() {
        val kid = Profile("kid", "Kid", null, kids = true)
        AccountCase(setOf(1), profile = kid).use { case ->
            case.playFirst()
            assertNull(case.controller.state.value.nextEpisode)
            assertEquals(ContinuationStatus.UNAVAILABLE, case.controller.state.value.nextEpisodeStatus)
            val before = case.controller.state.value
            case.clock.act { case.controller.playEpisode(second) }
            assertEquals(OFFLINE_ACTION_REASON, case.controller.state.value.playerNotice?.text)
            assertSame(before.playback, case.controller.state.value.playback)
        }
        AccountCase(setOf(1, 2), profile = kid).use { case ->
            case.playFirst()
            assertEquals(second.identity, case.controller.state.value.nextEpisode?.identity)
            case.clock.act { case.controller.playEpisode(second) }
            case.clock.until("the kid profile's downloaded next episode plays") {
                val state = case.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback?.uri?.startsWith("file://") == true
            }
        }
    }
}
