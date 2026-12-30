package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import org.viptv.app.components.ServerMessages

@OptIn(ExperimentalCoroutinesApi::class)
class LiveWarmingTest {
    private val warming = """{"error":"Live channels are still loading. Try again in a moment.","error_code":"live_channels_warming"}"""
    private val missing = """{"error":"This channel is no longer available.","error_code":"channel_not_found"}"""

    private fun channel(id: String) = LiveChannel(id, "m3u:1", Card(MediaIdentity(id, "live", emptyList()), provider_id = "m3u:1", title = id, badges = emptyList()))
    private fun page(vararg ids: String) = Json.encodeToString(LivePage(channels = ids.map(::channel), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE))
    private fun guide(id: String) = Json.encodeToString(LiveGuide(channel_id = id,
        programs = listOf(LiveProgram(id = "program", title = "Program", start_millis = 1000, end_millis = 2000)),
        availability = Availability.AVAILABLE))

    private inner class Fixture(scope: CoroutineScope, scheduler: TestCoroutineScheduler, answer: suspend (HttpRequestData, Int) -> Pair<HttpStatusCode, String>) {
        val paths = EngineRequests<String>()
        private var count = 0
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(scheduler)
                addHandler { request ->
                    count++
                    paths += request.url.encodedPath
                    val (status, body) = answer(request, count)
                    respond(body, status, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(
                screen = Screen.Live,
                selectedProfile = "1",
                livePage = LivePage(channels = listOf(channel("one"), channel("two")), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE),
                liveRecent = listOf(channel("three")),
                liveFavoritesAvailable = true,
                preferences = PreferencesSnapshot(),
            ).answering(Screen.Live)
        }
        fun close() {
            controller.job?.cancel()
            controller.liveGuideJob?.cancel()
            controller.liveGuideBatchJob?.cancel()
            controller.liveSurfGuideJob?.cancel()
            controller.playerSourcesJob?.cancel()
            controller.liveSurf.stop()
            controller.writes.jobs { true }.forEach { it.cancel() }
            remote.close()
        }
    }

    @Test fun liveSourcesWarmingStaysPendingAndRetriesWithBackoffThenSucceeds() = runTest {
        val f = Fixture(this, testScheduler) { _, attempt ->
            if (attempt <= 3) HttpStatusCode.ServiceUnavailable to warming
            else HttpStatusCode.OK to """{"streams":[{"id":"live-1","provider_id":"m3u:1","label":"Live 1080p"}]}"""
        }
        try {
            f.controller.chooseLiveSources("one")
            runCurrent()
            assertEquals(listOf("/api/profiles/1/live/one/sources"), f.paths.toList())
            assertEquals(Screen.Sources, f.controller.state.value.screen)
            assertTrue(f.controller.state.value.findingSources, "the source picker stays pending while warming")

            advanceTimeBy(1_999); runCurrent()
            assertEquals(1, f.paths.size)
            assertTrue(f.controller.state.value.findingSources)
            advanceTimeBy(1); runCurrent()
            assertEquals(2, f.paths.size)
            assertTrue(f.controller.state.value.findingSources, "the pending state survives the first retry")

            advanceTimeBy(3_999); runCurrent()
            assertEquals(2, f.paths.size)
            advanceTimeBy(1); runCurrent()
            assertEquals(3, f.paths.size)

            advanceTimeBy(7_999); runCurrent()
            assertEquals(3, f.paths.size)
            advanceTimeBy(1); runCurrent()
            assertEquals(4, f.paths.size)
            advanceUntilIdle()

            val state = f.controller.state.value
            assertEquals(listOf("live-1"), state.sources.map { it.id })
            assertFalse(state.findingSources)
            assertNull(state.error)
        } finally { f.close() }
    }

    @Test fun liveGuideWarmingStaysPendingAndRetriesWithBackoffThenSucceeds() = runTest {
        val f = Fixture(this, testScheduler) { request, attempt ->
            assertEquals("/api/profiles/1/live/one/guide", request.url.encodedPath)
            if (attempt <= 3) HttpStatusCode.ServiceUnavailable to warming else HttpStatusCode.OK to guide("one")
        }
        try {
            f.controller.showLiveGuide("one")
            advanceTimeBy(250); runCurrent()
            assertEquals(1, f.paths.size)
            assertTrue(f.controller.state.value.liveGuideLoading, "the guide stays pending while warming")
            assertNull(f.controller.state.value.error)

            advanceTimeBy(1_999); runCurrent()
            assertEquals(1, f.paths.size)
            advanceTimeBy(1); runCurrent()
            assertEquals(2, f.paths.size)
            assertTrue(f.controller.state.value.liveGuideLoading)

            advanceTimeBy(4_000); runCurrent()
            assertEquals(3, f.paths.size)
            assertTrue(f.controller.state.value.liveGuideLoading)

            advanceTimeBy(8_000); runCurrent()
            assertEquals(4, f.paths.size)
            advanceUntilIdle()

            val state = f.controller.state.value
            assertEquals(Availability.AVAILABLE, state.liveGuides["one"]?.availability)
            assertFalse(state.liveGuideLoading)
            assertNull(state.error)
        } finally { f.close() }
    }

    @Test fun liveGuideWarmingShowsTheBackendMessageAfterBoundedRetries() = runTest {
        val f = Fixture(this, testScheduler) { _, _ -> HttpStatusCode.ServiceUnavailable to warming }
        try {
            f.controller.showLiveGuide("one")
            advanceTimeBy(250); runCurrent()
            advanceUntilIdle()
            assertEquals(4, f.paths.size, "one request plus three bounded retries")
            val state = f.controller.state.value
            assertEquals(Availability.TEMPORARILYUNAVAILABLE, state.liveGuides["one"]?.availability)
            assertEquals("Live channels are still loading. Try again in a moment.", state.liveGuides["one"]?.reason)
            assertFalse(state.liveGuideLoading)
        } finally { f.close() }
    }

    @Test fun channelNotFoundOnSourcesShowsTheBackendMessageAndDropsTheChannelFromTheLineup() = runTest {
        val f = Fixture(this, testScheduler) { _, _ -> HttpStatusCode.NotFound to missing }
        try {
            f.controller.sourceMemory.rememberChannel("1", "one")
            f.controller.chooseLiveSources("one")
            advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/one/sources"), f.paths.toList(), "not-found is not retried")
            val state = f.controller.state.value
            assertEquals("This channel is no longer available.", state.error)
            assertEquals(listOf("two"), state.livePage?.channels?.map { it.id })
            assertEquals(listOf("three"), state.liveRecent.map { it.id })
            assertFalse("one" in f.controller.sourceMemory.recentChannels("1"))
        } finally { f.close() }
    }

    @Test fun channelNotFoundOnGuideShowsTheBackendMessageAndDropsTheChannelFromTheLineup() = runTest {
        val f = Fixture(this, testScheduler) { _, _ -> HttpStatusCode.NotFound to missing }
        try {
            f.controller.showLiveGuide("one")
            advanceTimeBy(250); runCurrent()
            advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/one/guide"), f.paths.toList(), "not-found is not retried")
            val state = f.controller.state.value
            assertEquals("This channel is no longer available.", state.error)
            assertEquals(listOf("two"), state.livePage?.channels?.map { it.id })
            assertEquals(listOf("three"), state.liveRecent.map { it.id })
            assertFalse(state.liveGuides.containsKey("one"))
            assertFalse(state.liveGuideLoading)
        } finally { f.close() }
    }

    @Test fun livePlaybackStartWarmingKeepsThePendingStartAndRetriesThenOpensTheStream() = runTest {
        var sourceReads = 0
        val f = Fixture(this, testScheduler) { request, _ ->
            if (request.url.encodedPath.endsWith("/sources")) {
                sourceReads++
                if (sourceReads <= 3) HttpStatusCode.ServiceUnavailable to warming
                else HttpStatusCode.OK to """{"streams":[{"id":"live-1","provider_id":"m3u:1","label":"Live 1080p"}]}"""
            } else HttpStatusCode.NotFound to "{}"
        }
        f.controller.leaseOpener = PlaybackLeaseOpener { connection, _, profile, _, _, _ ->
            RemotePlaybackLease(PlaybackInput("lease-1", "https://media.example/live.m3u8", profileId = profile, live = true), 20, connection, gateway = false)
        }
        try {
            f.controller.playLive("one")
            runCurrent()
            assertEquals(Screen.Player, f.controller.state.value.screen)
            assertTrue(f.controller.state.value.findingSources, "the player stays in its tuning state while warming")
            assertNull(f.controller.state.value.playback)
            assertEquals(1, sourceReads)

            advanceTimeBy(2_000); runCurrent()
            assertEquals(2, sourceReads)
            assertTrue(f.controller.state.value.findingSources)
            advanceTimeBy(4_000); runCurrent()
            assertEquals(3, sourceReads)
            assertTrue(f.controller.state.value.findingSources)
            advanceTimeBy(8_000); runCurrent()
            assertEquals(4, sourceReads)
            runCurrent()

            val state = f.controller.state.value
            assertEquals("lease-1", state.playback?.id)
            assertFalse(state.findingSources)
            assertNull(state.error)
            f.controller.closePlayer()
        } finally { f.close() }
    }

    @Test fun forbiddenSourcesKeepThePermissionErrorAndTheChannel() = runTest {
        val f = Fixture(this, testScheduler) { _, _ -> HttpStatusCode.Forbidden to """{"error":"Forbidden"}""" }
        try {
            f.controller.chooseLiveSources("one")
            advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/one/sources"), f.paths.toList(), "forbidden is not retried")
            val state = f.controller.state.value
            assertEquals(ServerMessages.REQUEST_REFUSED, state.error)
            assertEquals(listOf("one", "two"), state.livePage?.channels?.map { it.id })
            assertFalse(state.findingSources)
        } finally { f.close() }
    }

    @Test fun forbiddenGuideKeepsTheExistingGuideFailureAndTheChannel() = runTest {
        val f = Fixture(this, testScheduler) { _, _ -> HttpStatusCode.Forbidden to """{"error":"Forbidden"}""" }
        try {
            f.controller.showLiveGuide("one")
            advanceTimeBy(250); runCurrent()
            advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/one/guide"), f.paths.toList(), "forbidden is not retried")
            val state = f.controller.state.value
            assertEquals(Availability.TEMPORARILYUNAVAILABLE, state.liveGuides["one"]?.availability)
            assertEquals("Could not load the program guide.", state.liveGuides["one"]?.reason)
            assertEquals(listOf("one", "two"), state.livePage?.channels?.map { it.id })
        } finally { f.close() }
    }
}
