package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import io.ktor.http.content.TextContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.connection.sources
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseSource
import org.viptv.app.state.playEpisode
import org.viptv.app.state.playTitle
import org.viptv.app.state.previewDetailSources
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.ExternalId
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IptvDirectPlayTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val iptvOrigin = MetadataOrigin("iptv", connection_id = "iptv:7")
    private val iptvMovie = Card(
        identity = MediaIdentity("iptv:7:movie:42", "movie", emptyList()),
        provider_id = "iptv:7",
        title = "Regional Feature",
        badges = emptyList(),
        metadata_origin = iptvOrigin,
        direct_play = true,
    )
    private val iptvSeries = Card(
        identity = MediaIdentity("iptv:7:series:9", "series", emptyList()),
        provider_id = "iptv:7",
        title = "Provider Show",
        badges = emptyList(),
        metadata_origin = iptvOrigin,
        direct_play = true,
    )
    private val iptvEpisode = Card(
        identity = MediaIdentity(
            "iptv:7:series:9:1:2",
            "series",
            listOf(ExternalId("xtream_episode", "77")),
            EpisodeCoordinates("aired", 1, 2),
        ),
        provider_id = "iptv:7",
        title = "Episode 2",
        badges = emptyList(),
        parent_identity = iptvSeries.identity,
        metadata_origin = iptvOrigin,
        direct_play = true,
    )
    private val stremioMovie = Card(
        identity = MediaIdentity("tt0133093", "movie", listOf(ExternalId("imdb", "tt0133093"))),
        provider_id = "addon:21",
        title = "The Matrix",
        badges = emptyList(),
        direct_play = false,
    )

    @Test fun detailReadForwardsIptvProviderOrigin() = runBlocking {
        val seenQueries = mutableListOf<Map<String, List<String>>>()
        val detailPayload = Json.encodeToString(DetailSnapshot(iptvMovie, episodes = emptyList()))
        val client = HttpClient(MockEngine { request ->
            seenQueries += request.url.parameters.entries().associate { it.key to it.value }
            respond(detailPayload, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            remote.detailRead(iptvMovie)
            remote.detailRead("movie", "iptv:7:movie:42", provider = "iptv")
            remote.detailRead("movie", "iptv:7:movie:42", provider = "iptv:0")
        } finally {
            remote.close()
        }
        assertEquals(3, seenQueries.size)
        assertEquals(listOf("iptv"), seenQueries[0]["provider_id"])
        assertTrue(seenQueries[0].containsKey("metadata_origin"))
        assertTrue(seenQueries[0].containsKey("card"))
        assertEquals(listOf("iptv"), seenQueries[1]["provider_id"])
        assertNull(seenQueries[2]["provider_id"])
    }

    @Test fun streamsRequestForwardsIptvOriginAndResolvesSynchronously() = runBlocking {
        val requests = mutableListOf<Pair<HttpMethod, String>>()
        var streamBody: JsonObject? = null
        val client = HttpClient(MockEngine { request ->
            requests += request.method to request.url.encodedPath
            if (request.method == HttpMethod.Post && request.url.encodedPath == "/api/streams") {
                streamBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                respond(
                    """{"id":"direct-job","streams":[{"id":"iptv-stream-1","source_addon_id":"iptv:7","name":"Direct VOD","quality_height":1080}],"done":true,"direct_play":true}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            } else {
                error("Unexpected polling request ${request.method} ${request.url.encodedPath}")
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val published = mutableListOf<SourcesOutcome>()
        val outcome = try {
            remote.sources(iptvMovie) { published += it }
        } finally {
            remote.close()
        }
        assertEquals(listOf(HttpMethod.Post to "/api/streams"), requests)
        val body = requireNotNull(streamBody)
        assertEquals("iptv", body.getValue("metadata_provider_id").jsonPrimitive.content)
        assertTrue("metadata_origin" in body)
        assertFalse("metadata_addon_id" in body)
        assertEquals(listOf("iptv-stream-1"), outcome.candidates.map { it.id })
        assertEquals(listOf("iptv-stream-1"), published.last().candidates.map { it.id })
    }

    private inner class DirectPlayHarness(
        private val detail: DetailSnapshot,
        private val sourceSelection: String = "ask",
    ) {
        val fixture = LocalSetupFixture()
        val discovered = mutableListOf<Card>()
        val opened = mutableListOf<String>()
        val seenScreens = mutableListOf<Screen>()
        val candidate = SourceCandidate(
            id = "direct-1",
            provider_id = "iptv:7",
            label = "Direct Provider Stream",
            quality_height = 1080,
            presentation = SourcePresentation(provider_name = "Provider"),
        )
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot = detail
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                discovered += card
                val outcome = SourcesOutcome(listOf(candidate))
                publish(outcome)
                return outcome
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, SourceGroups())
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { ctrl ->
            ctrl.local = device
            ctrl.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "default",
                localMode = true,
                detail = detail,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = sourceSelection)),
            )
        }
        fun close() = fixture.close(controller)
    }

    @Test fun iptvMovieDirectPlaysWithoutOpeningSourcesEvenWhenProfileAsks() = runBlocking<Unit> {
        val harness = DirectPlayHarness(DetailSnapshot(iptvMovie, episodes = emptyList()), sourceSelection = "ask")
        try {
            harness.controller.playTitle(iptvMovie)
            val playing = withTimeout(5_000) { harness.controller.state.first { it.screen == Screen.Player && it.playback != null } }
            assertEquals("direct-1", playing.playback?.id)
            assertEquals(listOf("direct-1"), harness.opened)
            assertEquals(listOf(iptvMovie), harness.discovered)
        } finally {
            harness.close()
        }
    }

    @Test fun iptvSeriesAndEpisodeBypassSourcesPickerEvenWhenProfileAsks() = runBlocking<Unit> {
        val detail = DetailSnapshot(iptvSeries, episodes = listOf(iptvEpisode))
        val playHarness = DirectPlayHarness(detail, sourceSelection = "ask")
        try {
            playHarness.controller.playTitle(iptvSeries)
            val playing = withTimeout(5_000) { playHarness.controller.state.first { it.screen == Screen.Player && it.playback != null } }
            assertEquals("direct-1", playing.playback?.id)
            assertEquals(listOf(iptvEpisode), playHarness.discovered)
        } finally {
            playHarness.close()
        }

        val episodeTapHarness = DirectPlayHarness(detail, sourceSelection = "ask")
        try {
            episodeTapHarness.controller.chooseSource(iptvEpisode)
            val playing = withTimeout(5_000) { episodeTapHarness.controller.state.first { it.screen == Screen.Player && it.playback != null } }
            assertEquals("direct-1", playing.playback?.id)
            assertEquals(listOf(iptvEpisode), episodeTapHarness.discovered)
        } finally {
            episodeTapHarness.close()
        }

        val playerEpisodeHarness = DirectPlayHarness(detail, sourceSelection = "ask")
        try {
            playerEpisodeHarness.controller.playEpisode(iptvEpisode)
            val playing = withTimeout(5_000) { playerEpisodeHarness.controller.state.first { it.screen == Screen.Player && it.playback != null } }
            assertEquals("direct-1", playing.playback?.id)
        } finally {
            playerEpisodeHarness.close()
        }
    }

    @Test fun iptvDirectPlaySuppressesDetailSourcePreview() = runBlocking<Unit> {
        val harness = DirectPlayHarness(DetailSnapshot(iptvSeries, episodes = listOf(iptvEpisode)), sourceSelection = "ask")
        try {
            harness.controller.previewDetailSources(iptvSeries)
            harness.controller.previewDetailSources(iptvEpisode)
            delay(700)
            assertTrue(harness.discovered.isEmpty())
            assertNull(harness.controller.state.value.detailSourcePreview)
        } finally {
            harness.close()
        }
    }

    @Test fun standardStremioMovieStillOpensSourcesAndRunsPreviewWhenProfileAsks() = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val discovered = mutableListOf<Card>()
        val opened = mutableListOf<String>()
        val candidate = SourceCandidate("s1", "addon:21", "1080p", quality_height = 1080)
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot =
                DetailSnapshot(stremioMovie, episodes = emptyList())
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                discovered += card
                val outcome = SourcesOutcome(listOf(candidate))
                publish(outcome)
                return outcome
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources))
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { ctrl ->
            ctrl.local = device
            ctrl.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "default",
                localMode = true,
                detail = DetailSnapshot(stremioMovie, episodes = emptyList()),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")),
            )
        }
        try {
            controller.previewDetailSources(stremioMovie)
            val preview = withTimeout(5_000) { controller.state.first { it.detailSourcePreview?.settled == true } }.detailSourcePreview
            assertEquals(listOf("s1"), preview?.rows?.map { it.id })

            controller.playTitle(stremioMovie)
            val shown = withTimeout(5_000) { controller.state.first { it.screen == Screen.Sources && !it.findingSources } }
            assertEquals(Screen.Sources, shown.screen)
            assertTrue(opened.isEmpty())
        } finally {
            fixture.close(controller)
        }
    }
}
