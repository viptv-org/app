package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import org.viptv.app.components.ServerMessages

class LiveControllerTest {
    private fun channel(id: String) = LiveChannel(id, "m3u:1", Card(MediaIdentity(id, "live", emptyList()), provider_id = "m3u:1", title = id, badges = emptyList()))
    private fun page(vararg ids: String, next: String? = null) = Json.encodeToString(LivePage(channels = ids.map(::channel), groups = emptyList(), connections = emptyList(), next_cursor = next, complete = next == null, availability = Availability.AVAILABLE))
    private fun guide(id: String, available: Boolean = true) = Json.encodeToString(LiveGuide(channel_id = id,
        programs = if (available) listOf(LiveProgram(id = "program", title = "Program", start_millis = 1000, end_millis = 2000)) else emptyList(),
        availability = if (available) Availability.AVAILABLE else Availability.UNSUPPORTED, reason = if (available) null else "No XMLTV guide configured for this channel"))
    private inner class Fixture(scope: CoroutineScope, scheduler: TestCoroutineScheduler, status: (HttpRequestData) -> HttpStatusCode = { HttpStatusCode.OK }, reply: suspend (HttpRequestData) -> String) {
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val client = HttpClient(MockEngine) {
            engine { dispatcher = StandardTestDispatcher(scheduler); addHandler { request -> respond(reply(request), status(request), headers = headersOf(HttpHeaders.ContentType, "application/json")) } }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "1", livePage = LivePage(channels = listOf(channel("one"), channel("two")), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE), liveFavoritesAvailable = true)
        }
        fun close() { controller.job?.cancel(); controller.liveGuideJob?.cancel(); controller.liveGuideBatchJob?.cancel(); controller.liveSurfGuideJob?.cancel(); controller.cancelLiveFavoriteMutations(); remote.close() }
    }

    @Test fun surfingOntoAChannelWithNoStreamStaysInThePlayerOnTheStreamStillPlaying() = runTest {
        val asked = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request -> asked += request.url.encodedPath; """{"streams":[]}""" }
        try {
            val ring = f.controller.state.value.liveSurfChannels()
            f.controller.updateState { it.copy(screen = Screen.Player, sourceTitle = ring.first().channel.card) }
            f.controller.liveSurf.start(ring, "one")
            f.controller.liveSurf.step(1)
            advanceTimeBy(org.viptv.app.features.live.SurfSettleMillis); advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/two/sources"), asked)
            val state = f.controller.state.value
            assertEquals(Screen.Player, state.screen)
            assertEquals(ring.first().channel.card, state.sourceTitle)
            assertNull(state.error)
            assertEquals("two", f.controller.liveSurf.view.unplayable)
            assertTrue(f.controller.liveSurf.owns(state.sourceTitle))
        } finally { f.controller.liveSurf.stop(); f.close() }
    }

    @Test fun theGuideOverThePlayerFiltersSearchesPagesAndTunesChannelsLoadedAfterPlaybackStarted() = runTest {
        val sources = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            val path = request.url.encodedPath
            val query = request.url.parameters
            when {
                path.endsWith("/sources") -> { sources += path; """{"streams":[]}""" }
                path.endsWith("/favorites") -> """{"channel_ids":["two"]}"""
                path.endsWith("/live/guides") -> """{"guides":[]}"""
                path.endsWith("/guide") -> guide(path.split("/").dropLast(1).last())
                query["search"] == "five" -> page("five")
                query["group_id"] == "sport" && query["offset"] == "2" -> page("five")
                query["group_id"] == "sport" -> page("three", "four", next = "2")
                else -> page("one", "two")
            }
        }
        try {
            val ring = f.controller.state.value.liveSurfChannels()
            f.controller.updateState { it.copy(screen = Screen.Player, sourceTitle = ring.first().channel.card) }
            f.controller.liveSurf.start(ring, "one")
            fun shown() = f.controller.state.value.livePage!!.channels.map { it.id }

            f.controller.filterLive("sport"); advanceUntilIdle()
            assertEquals(listOf("three", "four"), shown(), "a group chip loads its channels")
            f.controller.moreLive(); advanceUntilIdle()
            assertEquals(listOf("three", "four", "five"), shown(), "load more appends the next page")
            f.controller.filterLiveFavorites(); advanceUntilIdle()
            assertTrue(f.controller.state.value.liveFavoritesOnly)
            assertEquals(listOf("one", "two"), shown(), "Favourites reloads the directory without the group")
            assertTrue(f.controller.state.value.isLiveFavorite("two"))
            f.controller.filterLive(null); advanceUntilIdle()
            assertEquals(listOf("one", "two"), shown(), "All channels reloads the whole directory")
            f.controller.searchLive("five"); advanceUntilIdle()
            assertEquals(listOf("five"), shown(), "a search narrows the guide")
            assertNull(f.controller.state.value.error)

            assertTrue(f.controller.chooseLiveChannel("five"))
            advanceUntilIdle()
            assertEquals("five", f.controller.liveSurf.playing?.id)
            assertEquals(listOf("/api/profiles/1/live/five/sources"), sources.toList(), "choosing a channel loaded after playback started tunes it")
            assertTrue(f.controller.liveSurf.owns(f.controller.state.value.sourceTitle), "the player keeps its surf while the new channel tunes")
            assertEquals(listOf("five"), f.controller.liveSurf.around("five"), "surfing continues within the list the channel was chosen from")
        } finally { f.controller.liveSurf.stop(); f.close() }
    }

    @Test fun recentResolvesStoredChannelsFromDirectoryPagesNotYetLoaded() = runTest {
        val offsets = EngineRequests<String>()
        val tuned = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/sources") -> { tuned += path.split("/").dropLast(1).last(); """{"streams":[]}""" }
                path.endsWith("/guides") || path.endsWith("/guide") -> """{"guides":[]}"""
                else -> { val offset = request.url.parameters["offset"] ?: "0"; offsets += offset
                    assertEquals("m3u:1", request.url.parameters["connection_id"]); assertNull(request.url.parameters["group_id"])
                    when (offset) { "2" -> page("three", "four", next = "4"); "4" -> page("five"); else -> page("one", "two", next = "2") } }
            }
        }
        try {
            f.controller.updateState { it.copy(liveQuery = LiveQuery(connection_id = "m3u:1", offset = 0), livePage = it.livePage!!.copy(next_cursor = "2", complete = false)) }
            listOf("gone", "one", "five").forEach { f.controller.sourceMemory.rememberChannel("1", it) }

            f.controller.loadLiveRecent(); advanceUntilIdle()
            assertEquals(listOf("five"), f.controller.state.value.liveRecent.map { it.id }, "a recent channel beyond the loaded page resolves from the directory")
            assertEquals(listOf("2", "4"), offsets.toList(), "the search continues after the loaded page to the directory's end")
            assertEquals(listOf("one", "two"), f.controller.state.value.livePage!!.channels.map { it.id }, "the guide's pages stay as they were")

            f.controller.loadLiveRecent(); advanceUntilIdle()
            assertEquals(listOf("2", "4"), offsets.toList(), "a channel the whole directory lacks is not searched for again")

            f.controller.updateState { it.copy(screen = Screen.Player) }
            assertTrue(f.controller.chooseLiveChannel("five"))
            advanceUntilIdle()
            assertEquals(listOf("five"), tuned.toList(), "a resolved recent channel tunes from the guide over the player")
            assertEquals(listOf("five", "one"), f.controller.liveSurf.around("five"), "surfing from it walks the Recent list")
        } finally { f.controller.liveSurf.stop(); f.close() }
    }

    @Test fun surfingAndNumberEntryReachChannelsOnDirectoryPagesNotYetLoaded() = runTest {
        val offsets = EngineRequests<String>()
        val limits = EngineRequests<String>()
        val tuned = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/sources") -> { tuned += path.split("/").dropLast(1).last(); """{"streams":[]}""" }
                path.endsWith("/guides") || path.endsWith("/guide") -> """{"guides":[]}"""
                else -> { val offset = request.url.parameters["offset"] ?: "0"; offsets += offset; limits += request.url.parameters["limit"].orEmpty()
                    when (offset) { "2" -> page("three", "four", next = "4"); "4" -> page("five"); else -> page("one", "two", next = "2") } }
            }
        }
        try {
            f.controller.updateState { it.copy(screen = Screen.Player, livePage = it.livePage!!.copy(next_cursor = "2", complete = false)) }
            fun settle() { advanceTimeBy(org.viptv.app.features.live.SurfSettleMillis); advanceUntilIdle() }

            f.controller.startLiveSurf("two")
            f.controller.liveSurf.step(1); settle()
            assertEquals("three", f.controller.liveSurf.playing?.id, "Channel Up past the loaded page moves on to the next page")
            assertEquals(listOf("2"), offsets.toList())
            assertEquals(listOf("200"), limits.toList(), "on-demand pages ask for 200 channels")

            f.controller.liveSurf.digit(5)
            advanceTimeBy(org.viptv.app.features.live.NumberEntryMillis); advanceUntilIdle()
            assertEquals("five", f.controller.liveSurf.playing?.id, "an exact number on an unloaded page tunes")
            assertNull(f.controller.liveSurf.view.entry)

            f.controller.liveSurf.step(1); settle()
            assertEquals("one", f.controller.liveSurf.playing?.id, "Channel Up wraps only after the last page")

            f.controller.startLiveSurf("one")
            f.controller.liveSurf.step(-1); settle()
            assertEquals("five", f.controller.liveSurf.playing?.id, "Channel Down from the first channel wraps to the last channel of the whole directory")
            assertEquals(listOf("three", "five", "one", "five"), tuned.toList())
            assertEquals(listOf(listOf("one", "two")), listOf(f.controller.state.value.livePage!!.channels.map { it.id }), "surfing leaves the guide's pages alone")
        } finally { f.controller.liveSurf.stop(); f.close() }
    }

    @Test fun surfNumbersAreTheProvidersNumberElseTheListPosition() {
        val state = ApplicationState(livePage = LivePage(channels = listOf(channel("one").copy(number = 3625), channel("two")), groups = emptyList(),
            connections = emptyList(), complete = true, availability = Availability.AVAILABLE))
        assertEquals(listOf(3625L, 2L), state.liveSurfChannels().map { it.number })
    }

    @Test fun favoriteToggleIsDeduplicatedUsesProfileRoutesAndDoesNotEnterVodLibrary() = runTest {
        val finish = CompletableDeferred<Unit>(); val writes = EngineRequests<HttpMethod>()
        val f = Fixture(this, testScheduler) { request ->
            assertEquals("/api/profiles/1/live/one/favorite", request.url.encodedPath)
            writes += request.method
            if (request.method == HttpMethod.Put) { finish.await(); """{"channel_ids":["one"]}""" } else """{"channel_ids":[]}"""
        }
        try {
            f.controller.toggleLiveFavorite("one"); f.controller.toggleLiveFavorite("one")
            runCurrent()
            assertEquals(listOf(HttpMethod.Put), writes)
            assertTrue(f.controller.state.value.mutations.isPending(liveFavoriteTarget("one")))
            assertTrue(f.controller.state.value.isLiveFavorite("one"), "the star flips in the frame of the press")
            finish.complete(Unit); advanceUntilIdle()
            assertEquals(setOf("one"), f.controller.state.value.liveFavorites)
            assertFalse(f.controller.state.value.mutations.isPending(liveFavoriteTarget("one")))
            assertTrue(f.controller.state.value.library.isEmpty())
            f.controller.toggleLiveFavorite("one"); runCurrent()
            assertFalse(f.controller.state.value.isLiveFavorite("one"), "the second press flips it back at once")
            advanceUntilIdle()
            assertEquals(listOf(HttpMethod.Put, HttpMethod.Delete), writes); assertTrue(f.controller.state.value.liveFavorites.isEmpty())
        } finally { finish.complete(Unit); f.close() }
    }

    @Test fun aFailedFavoriteRevertsInPlaceAndRetriesTheSameWrite() = runTest {
        var fail = true; val writes = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            writes += request.method.value
            if (fail) { fail = false; throw java.io.IOException("The write did not answer") } else """{"channel_ids":["one"]}"""
        }
        try {
            f.controller.toggleLiveFavorite("one")
            assertTrue(f.controller.state.value.isLiveFavorite("one"), "the star flips in the frame of the press")
            advanceUntilIdle()
            assertFalse(f.controller.state.value.isLiveFavorite("one"), "a rejected write puts the star back")
            assertNotNull(f.controller.state.value.mutations.failure(liveFavoriteTarget("one")))
            assertFalse(f.controller.state.value.mutations.isPending(liveFavoriteTarget("one")))
            f.controller.retryMutation(liveFavoriteTarget("one"))
            assertTrue(f.controller.state.value.isLiveFavorite("one"), "the retry publishes the same prediction")
            advanceUntilIdle()
            assertEquals(listOf("PUT", "PUT"), writes)
            assertEquals(setOf("one"), f.controller.state.value.liveFavorites)
            assertNull(f.controller.state.value.mutations.failure(liveFavoriteTarget("one")))
        } finally { f.close() }
    }

    @Test fun aBareForbiddenFavoriteSaysSoWithoutBlamingTheProfileOrOfferingRetry() = runTest {
        val f = Fixture(this, testScheduler, status = { HttpStatusCode.Forbidden }) { """{"error":"Forbidden"}""" }
        try {
            f.controller.toggleLiveFavorite("one"); advanceUntilIdle()
            assertFalse(f.controller.state.value.isLiveFavorite("one"))
            assertEquals("$COULD_NOT_SAVE ${ServerMessages.REQUEST_REFUSED}", f.controller.state.value.mutations.failure(liveFavoriteTarget("one")))
            assertFalse(f.controller.state.value.mutations.canRetry(liveFavoriteTarget("one")))
        } finally { f.close() }
    }

    @Test fun siblingMutationResponsesCannotUndoEachOtherWhenSnapshotsArriveOutOfOrder() = runTest {
        val first = CompletableDeferred<Unit>(); val second = CompletableDeferred<Unit>()
        val f = Fixture(this, testScheduler) { request ->
            if (request.url.encodedPath.contains("/one/")) { first.await(); """{"channel_ids":["one"]}""" }
            else { second.await(); """{"channel_ids":["one","two"]}""" }
        }
        try {
            f.controller.toggleLiveFavorite("one"); f.controller.toggleLiveFavorite("two"); runCurrent()
            assertEquals(setOf("one", "two"), f.controller.state.value.liveFavorites)
            second.complete(Unit); runCurrent(); assertEquals(setOf("one", "two"), f.controller.state.value.liveFavorites)
            first.complete(Unit); advanceUntilIdle(); assertEquals(setOf("one", "two"), f.controller.state.value.liveFavorites)
        } finally { first.complete(Unit); second.complete(Unit); f.close() }
    }

    @Test fun aConfirmedFavoriteSettlesAfterAnHttpGatewayTimeoutWithoutResending() = runTest {
        val finish = CompletableDeferred<Unit>()
        val requests = EngineRequests<String>()
        val f = Fixture(this, testScheduler, status = { request ->
            if (request.method == HttpMethod.Put) HttpStatusCode.GatewayTimeout else HttpStatusCode.OK
        }) { request ->
            requests += "${request.method.value} ${request.url.encodedPath}"
            if (request.method == HttpMethod.Put) { finish.await(); """{"error":"Gateway timeout"}""" }
            else """{"channel_ids":["one"]}"""
        }
        try {
            f.controller.toggleLiveFavorite("one"); runCurrent()
            f.controller.refreshLiveFavorites(); runCurrent()
            assertTrue(f.controller.state.value.mutations.isPending(liveFavoriteTarget("one")))
            finish.complete(Unit); advanceUntilIdle()
            val state = f.controller.state.value
            assertEquals(setOf("one"), state.liveFavorites)
            assertTrue(state.mutations.entries.isEmpty())
            assertEquals(listOf("PUT /api/profiles/1/live/one/favorite", "GET /api/profiles/1/live/favorites"), requests.toList())
        } finally { finish.complete(Unit); f.close() }
    }

    @Test fun aReadForAnotherProfileCannotConfirmTheSameChannelOnAnOutstandingWrite() = runTest {
        val finish = CompletableDeferred<Unit>()
        val requests = EngineRequests<String>()
        val f = Fixture(this, testScheduler, status = { request ->
            if (request.method == HttpMethod.Put) HttpStatusCode.GatewayTimeout else HttpStatusCode.OK
        }) { request ->
            requests += request.url.encodedPath
            if (request.method == HttpMethod.Put) { finish.await(); """{"error":"Gateway timeout"}""" }
            else """{"channel_ids":["one"]}"""
        }
        try {
            f.controller.toggleLiveFavorite("one"); runCurrent()
            val writing = f.controller.state.value
            f.controller.mutable.value = writing.copy(selectedProfile = "2", liveFavorites = emptySet(), mutations = PendingMutations())
            f.controller.refreshLiveFavorites(); runCurrent()
            assertEquals(setOf("one"), f.controller.state.value.liveFavorites)
            assertEquals(listOf("/api/profiles/1/live/one/favorite", "/api/profiles/2/live/favorites"), requests.toList())
            f.controller.mutable.value = writing
            finish.complete(Unit); advanceUntilIdle()
            assertFalse(f.controller.state.value.isLiveFavorite("one"))
            assertTrue(f.controller.state.value.mutations.canRetry(liveFavoriteTarget("one")))
        } finally { finish.complete(Unit); f.close() }
    }

    @Test fun aFavoriteReadFromBeforeTheLiveScopeResetCannotPublishInTheNewScope() = runTest {
        val read = CompletableDeferred<Unit>()
        val requests = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            requests += request.url.encodedPath
            read.await(); """{"channel_ids":["one"]}"""
        }
        try {
            f.controller.refreshLiveFavorites(); runCurrent()
            assertEquals(listOf("/api/profiles/1/live/favorites"), requests.toList())
            f.controller.resetLiveRequests()
            f.controller.updateState { it.copy(liveFavorites = setOf("two")) }
            read.complete(Unit); advanceUntilIdle()
            assertEquals(setOf("two"), f.controller.state.value.liveFavorites)
        } finally { read.complete(Unit); f.close() }
    }

    @Test fun lateFavoriteResponseCannotChangeAnotherProfile() = runTest {
        val finish = CompletableDeferred<Unit>()
        val f = Fixture(this, testScheduler) { finish.await(); """{"channel_ids":["one"]}""" }
        try {
            f.controller.toggleLiveFavorite("one"); runCurrent()
            f.controller.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "2", liveFavorites = setOf("other"))
            finish.complete(Unit); advanceUntilIdle()
            assertEquals(setOf("other"), f.controller.state.value.liveFavorites); assertTrue(f.controller.state.value.mutations.entries.isEmpty())
        } finally { finish.complete(Unit); f.close() }
    }

    @Test fun failedGuideCanRetryButValidGuideUsesCacheAndForcedRetryDoesNotReloadChannels() = runTest {
        var reads = 0
        val f = Fixture(this, testScheduler) { request ->
            assertTrue(request.url.encodedPath.endsWith("/guide")); reads++
            if (reads == 1) """{"channel_id":"one","programs":[],"availability":"TemporarilyUnavailable","reason":"Try again"}""" else guide("one")
        }
        try {
            f.controller.showLiveGuide("one"); advanceUntilIdle(); assertEquals(1, reads)
            f.controller.showLiveGuide("one"); advanceUntilIdle(); assertEquals(2, reads)
            f.controller.showLiveGuide("one"); advanceUntilIdle(); assertEquals(2, reads)
            f.controller.retryLiveGuide(); advanceUntilIdle(); assertEquals(3, reads)
            assertEquals(Availability.AVAILABLE, f.controller.state.value.liveGuides["one"]?.availability); assertFalse(f.controller.state.value.liveGuideLoading)
        } finally { f.close() }
    }

    @Test fun aBatchedGuideArrivingBeforeTheSelectionDebounceSkipsThePerChannelRequest() = runTest {
        val paths = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            paths += request.url.encodedPath
            if (request.url.encodedPath.endsWith("/guides")) """{"guides":[${guide("one")}]}""" else guide("one")
        }
        try {
            f.controller.showLiveGuide("one")
            f.controller.loadLiveGuides(listOf("one"))
            runCurrent()
            assertEquals(listOf("/api/profiles/1/live/guides"), paths.toList(), "the batch answers the selected channel")
            assertEquals(Availability.AVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
            advanceTimeBy(kotlin.time.Duration.parse("251ms")); advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/guides"), paths.toList(), "the selection debounce does not follow up with a per-channel request")
        } finally { f.close() }
    }

    @Test fun visibleRowsLoadTheirGuidesInOneBatchAndFreshGuidesAreNotAskedAgain() = runTest {
        val bodies = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            assertEquals("/api/profiles/1/live/guides", request.url.encodedPath); assertEquals(HttpMethod.Post, request.method)
            bodies += (request.body as io.ktor.http.content.TextContent).text
            """{"guides":[${guide("one")},${guide("two")}]}"""
        }
        try {
            f.controller.loadLiveGuides(listOf("one", "two", "missing")); advanceUntilIdle()
            assertEquals(1, bodies.size)
            val sent = Json.parseToJsonElement(bodies.single()).jsonObject
            assertEquals(listOf("one", "two"), sent.getValue("channel_ids").jsonArray.map { it.jsonPrimitive.content })
            assertTrue(sent.getValue("to").jsonPrimitive.long > sent.getValue("from").jsonPrimitive.long)
            assertEquals(setOf("one", "two"), f.controller.state.value.liveGuides.keys)
            f.controller.loadLiveGuides(listOf("one", "two")); advanceUntilIdle()
            assertEquals(1, bodies.size, "a guide fetched in the last minute is not asked again")
        } finally { f.close() }
    }

    private fun pending(id: String) = """{"channel_id":"$id","programs":[],"availability":"TemporarilyUnavailable","reason":"Guide still loading"}"""
    private fun asked(body: String) = Json.parseToJsonElement(body).jsonObject.getValue("channel_ids").jsonArray.map { it.jsonPrimitive.content }

    @Test fun aGuideStillLoadingIsAskedAgainOnItsOwnAndShowsWithoutUserInput() = runTest {
        val batches = EngineRequests<List<String>>()
        val f = Fixture(this, testScheduler) { request ->
            val ids = asked((request.body as io.ktor.http.content.TextContent).text); batches += ids
            """{"guides":[${ids.joinToString(",") { if (it == "one" && batches.size == 1) pending(it) else guide(it) }}]}"""
        }
        try {
            f.controller.loadLiveGuides(listOf("one", "two")); runCurrent()
            assertEquals(Availability.TEMPORARILYUNAVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
            val shown = f.controller.state.value.liveGuides["two"]
            advanceTimeBy(LiveGuideRetryDelays[0] - kotlin.time.Duration.parse("1ms")); runCurrent()
            assertEquals(1, batches.size, "the retry waits for its delay")
            advanceTimeBy(kotlin.time.Duration.parse("1ms")); runCurrent()
            assertEquals(listOf(listOf("one", "two"), listOf("one")), batches.toList(), "only the unavailable channel is asked again")
            assertEquals(Availability.AVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
            assertSame(shown, f.controller.state.value.liveGuides["two"], "a guide already shown is left alone")
            advanceUntilIdle(); assertEquals(2, batches.size)
        } finally { f.close() }
    }

    @Test fun aGuideThatStaysUnavailableIsRetriedTwiceThenLeftAlone() = runTest {
        val batches = EngineRequests<List<String>>()
        val f = Fixture(this, testScheduler) { request ->
            val ids = asked((request.body as io.ktor.http.content.TextContent).text); batches += ids
            """{"guides":[${ids.joinToString(",", transform = ::pending)}]}"""
        }
        try {
            f.controller.loadLiveGuides(listOf("one")); runCurrent()
            advanceTimeBy(LiveGuideRetryDelays[0]); runCurrent(); assertEquals(2, batches.size)
            advanceTimeBy(LiveGuideRetryDelays[1]); runCurrent(); assertEquals(3, batches.size)
            advanceTimeBy(kotlin.time.Duration.parse("10m")); advanceUntilIdle()
            assertEquals(3, batches.size, "at most two retries per channel while it stays in view")
            assertEquals(Availability.TEMPORARILYUNAVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
        } finally { f.close() }
    }

    @Test fun guideRetriesStopWhenTheChannelScrollsAwayOrLiveIsLeft() = runTest {
        val batches = EngineRequests<List<String>>()
        val f = Fixture(this, testScheduler) { request ->
            val ids = asked((request.body as io.ktor.http.content.TextContent).text); batches += ids
            """{"guides":[${ids.joinToString(",", transform = ::pending)}]}"""
        }
        try {
            f.controller.loadLiveGuides(listOf("one")); runCurrent()
            f.controller.loadLiveGuides(listOf("two")); runCurrent()
            advanceTimeBy(LiveGuideRetryDelays[0]); runCurrent()
            assertEquals(listOf(listOf("one"), listOf("two"), listOf("two")), batches.toList(), "a channel no longer in view is not retried")
            f.controller.mutable.value = f.controller.state.value.copy(screen = Screen.Home)
            advanceTimeBy(kotlin.time.Duration.parse("1m")); runCurrent()
            assertEquals(3, batches.size, "leaving Live stops the retries")
        } finally { f.close() }
    }

    @Test fun aGuideBatchThatFailsShowsUnavailableButSchedulesNoRetry() = runTest {
        val batches = EngineRequests<String>()
        val f = Fixture(this, testScheduler, status = { HttpStatusCode.InternalServerError }) { request -> batches += request.url.encodedPath; """{"error":"down"}""" }
        try {
            f.controller.loadLiveGuides(listOf("one")); runCurrent()
            assertEquals(Availability.TEMPORARILYUNAVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
            advanceTimeBy(kotlin.time.Duration.parse("1m")); runCurrent()
            assertEquals(1, batches.size, "only a guide the server reports as still loading is retried")
        } finally { f.close() }
    }

    @Test fun theSurfBannersGuideStillLoadingIsAskedAgainAndShowsWithoutUserInput() = runTest {
        val paths = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request ->
            val id = request.url.encodedPath.split("/").dropLast(1).last(); paths += id
            if (id == "one" && paths.count { it == "one" } == 1) pending(id) else guide(id)
        }
        try {
            f.controller.updateState { it.copy(screen = Screen.Player) }
            f.controller.loadLiveSurfGuides(listOf("one", "two")); runCurrent()
            assertEquals(Availability.TEMPORARILYUNAVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
            val shown = f.controller.state.value.liveGuides["two"]
            advanceTimeBy(LiveGuideRetryDelays[0]); runCurrent()
            assertEquals(listOf("one", "two", "one"), paths.toList(), "only the unavailable channel is asked again")
            assertEquals(Availability.AVAILABLE, f.controller.state.value.liveGuides["one"]?.availability)
            assertSame(shown, f.controller.state.value.liveGuides["two"], "a guide already shown is left alone")
            advanceUntilIdle(); assertEquals(3, paths.size)
        } finally { f.close() }
    }

    @Test fun withoutTheBatchedRouteGuidesLoadPerChannelAndTheRouteIsNotRetried() = runTest {
        val paths = EngineRequests<String>()
        val f = Fixture(this, testScheduler, status = { if (it.url.encodedPath.endsWith("/live/guides")) HttpStatusCode.NotFound else HttpStatusCode.OK }) { request ->
            paths += request.url.encodedPath
            if (request.url.encodedPath.endsWith("/live/guides")) """{"error":"not found"}""" else guide(request.url.encodedPath.split("/").dropLast(1).last())
        }
        try {
            f.controller.loadLiveGuides(listOf("one")); advanceUntilIdle()
            assertEquals(listOf("/api/profiles/1/live/guides", "/api/profiles/1/live/one/guide"), paths.toList())
            f.controller.loadLiveGuides(listOf("two")); advanceUntilIdle()
            assertEquals("/api/profiles/1/live/two/guide", paths.last()); assertEquals(3, paths.size)
            assertEquals(setOf("one", "two"), f.controller.state.value.liveGuides.keys)
        } finally { f.close() }
    }

    @Test fun aGuideBatchThatArrivesAfterLeavingLiveIsDropped() = runTest {
        val finish = CompletableDeferred<Unit>()
        val f = Fixture(this, testScheduler) { finish.await(); guide("one") }
        try {
            f.controller.loadLiveGuides(listOf("one")); runCurrent()
            f.controller.mutable.value = f.controller.state.value.copy(screen = Screen.Home)
            finish.complete(Unit); advanceUntilIdle()
            assertTrue(f.controller.state.value.liveGuides.isEmpty())
        } finally { finish.complete(Unit); f.close() }
    }

    @Test fun guideResponseIsFencedByCurrentChannelProfileAndVisibleLiveRoute() = runTest {
        val finish = CompletableDeferred<Unit>()
        val f = Fixture(this, testScheduler) { finish.await(); guide("one") }
        try {
            f.controller.showLiveGuide("one"); advanceTimeBy(250); runCurrent()
            f.controller.mutable.value = f.controller.state.value.copy(screen = Screen.Home)
            finish.complete(Unit); advanceUntilIdle(); assertTrue(f.controller.state.value.liveGuides.isEmpty())
            f.controller.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "2", livePage = LivePage(channels = listOf(channel("two")), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.UNSUPPORTED))
            f.controller.showLiveGuide("one"); advanceUntilIdle(); assertTrue(f.controller.state.value.liveGuides.isEmpty())
        } finally { finish.complete(Unit); f.close() }
    }

    @Test fun favoritesFilterAutomaticallyTraversesEmptyFilteredPagesWithoutManualLoadMore() = runTest {
        val offsets = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":["two"]}"""
            request.url.encodedPath.endsWith("/guide") -> guide("two", false)
            else -> { val offset = request.url.parameters["offset"] ?: "0"; offsets += offset; if (offset == "0") page("one", next = "100") else page("two", next = "200") }
        } }
        try {
            f.controller.filterLiveFavorites(); advanceUntilIdle()
            assertEquals(listOf("0", "100"), offsets); assertTrue(f.controller.state.value.liveFavoritesOnly)
            assertEquals(listOf("two"), f.controller.state.value.livePage!!.channels.filter { it.id in f.controller.state.value.liveFavorites }.map { it.id })
            f.controller.moreLive(); advanceUntilIdle(); assertEquals(listOf("0", "100"), offsets, "All known favourites are loaded; do not scan unrelated pages")
            assertEquals("two", f.controller.state.value.liveGuideChannel)
            assertEquals(Availability.UNSUPPORTED, f.controller.state.value.liveGuides["two"]?.availability)
            assertTrue(f.controller.state.value.liveFavoritesAvailable, "A missing EPG does not disable host favourites")
        } finally { f.close() }
    }

    @Test fun emptyFavoriteSnapshotDoesNotScanEntireDirectoryAndRepeatedCursorFailsSafely() = runTest {
        var reads = 0; var saved = false
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> if (saved) """{"channel_ids":["two"]}""" else """{"channel_ids":[]}"""
            request.url.encodedPath.endsWith("/guide") -> guide("one", false)
            else -> { reads++; page("one", next = "0") }
        } }
        try {
            f.controller.filterLiveFavorites(); advanceUntilIdle(); assertEquals(1, reads); assertNull(f.controller.state.value.error)
            saved = true; f.controller.filterLiveFavorites(); advanceUntilIdle()
            assertEquals(2, reads); assertContains(f.controller.state.value.error.orEmpty(), "continue loading channels")
        } finally { f.close() }
    }
    @Test fun sparseFavoritePaginationContinuesAcrossPagesWithNoNewVisibleMatches() = runTest {
        val offsets = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":["one","four"]}"""
            request.url.encodedPath.endsWith("/guide") -> guide("one", false)
            else -> { val offset = request.url.parameters["offset"] ?: "0"; offsets += offset
                when (offset) { "0" -> page("one", next = "100"); "100" -> page("two", next = "200"); else -> page("four") }
            }
        } }
        try {
            f.controller.filterLiveFavorites(); advanceUntilIdle(); assertEquals(listOf("0"), offsets)
            f.controller.moreLive(); advanceUntilIdle()
            assertEquals(listOf("0", "100", "200"), offsets)
            assertEquals(setOf("one", "four"), f.controller.state.value.livePage!!.channels.filter { it.id in f.controller.state.value.liveFavorites }.map { it.id }.toSet())
        } finally { f.close() }
    }

    private fun connections() = listOf("m3u:1" to "Playlist", "xtream:2" to "Other feed").map { (id, name) ->
        IntegrationConnection(id, if (id.startsWith("m3u")) "m3u" else "xtream", "local", "1", name, true, 0, listOf(Capability.LIVETV))
    }
    private fun feedPage(feed: String, vararg ids: String, next: String? = null) = Json.encodeToString(LivePage(
        channels = ids.map { channel(it).let { channel -> channel.copy(connection_id = feed, card = channel.card.copy(provider_id = feed)) } },
        groups = emptyList(), connections = connections(), next_cursor = next, complete = next == null, availability = Availability.AVAILABLE))

    @Test fun advertisedHostConnectionsSelectTheFeedAndResetItsGuideAndPaging() = runTest {
        val queries = EngineRequests<Parameters>()
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":["one"]}"""
            request.url.encodedPath.endsWith("/guide") -> guide(if (request.url.encodedPath.contains("/one/")) "one" else "three", false)
            else -> { queries += request.url.parameters; val feed = request.url.parameters["connection_id"] ?: "m3u:1"; feedPage(feed, if (feed == "m3u:1") "one" else "three", next = "100") }
        } }
        try {
            f.controller.mutable.value = f.controller.state.value.copy(liveOrganize = LiveOrganizeState(settings = LiveViewSettings(combineSources = false), loaded = true))
            f.controller.refreshLive(); advanceUntilIdle()
            assertEquals(listOf("m3u:1", "xtream:2"), f.controller.state.value.livePage!!.connections.map { it.id })
            assertEquals("m3u:1", f.controller.state.value.liveQuery.connection_id)
            f.controller.mutable.value = f.controller.state.value.copy(liveQuery = f.controller.state.value.liveQuery.copy(group_id = "old-group", offset = 500))
            f.controller.selectLiveConnection("xtream:2"); advanceUntilIdle()
            assertEquals("xtream:2", queries.last()["connection_id"]); assertEquals("0", queries.last()["offset"]); assertNull(queries.last()["group_id"])
            assertEquals(listOf("three"), f.controller.state.value.livePage!!.channels.map { it.id })
            assertFalse(f.controller.state.value.liveGuides.containsKey("one"))
            val before = queries.size; f.controller.selectLiveConnection("foreign-feed"); advanceUntilIdle(); assertEquals(before, queries.size)
        } finally { f.close() }
    }

    @Test fun aSingleProviderRawPageKeepsAllSourcesBeforeLiveSettingsLoad() = runTest {
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
            request.url.encodedPath.endsWith("/guide") -> guide("one", false)
            else -> feedPage("m3u:1", "one")
        } }
        try {
            assertFalse(f.controller.state.value.liveOrganize.loaded)
            f.controller.refreshLive(); advanceUntilIdle()
            assertNull(f.controller.state.value.liveQuery.connection_id)
        } finally { f.close() }
    }

    @Test fun aSearchReScopesTheSameLiveQueryAndABlankTermClearsIt() = runTest {
        val queries = EngineRequests<Parameters>()
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
            request.url.encodedPath.endsWith("/guide") -> guide("one")
            else -> { queries += request.url.parameters; page(if (request.url.parameters["search"] == null) "one" else "news") }
        } }
        try {
            f.controller.mutable.value = f.controller.state.value.copy(liveQuery = f.controller.state.value.liveQuery.copy(group_id = "sport", offset = 500))
            f.controller.searchLive("  news  "); advanceUntilIdle()
            assertEquals("news", queries.last()["search"], "the term is trimmed and sent to the scoped query")
            assertEquals("sport", queries.last()["group_id"], "a search narrows the chosen group, it does not drop it")
            assertEquals("0", queries.last()["offset"])
            assertEquals("news", f.controller.state.value.liveQuery.search)
            assertEquals(listOf("news"), f.controller.state.value.livePage!!.channels.map { it.id })
            val repeated = queries.size; f.controller.searchLive("news"); advanceUntilIdle()
            assertEquals(repeated, queries.size, "the same term does not re-request")
            f.controller.searchLive("   "); advanceUntilIdle()
            assertNull(queries.last()["search"], "a blank term asks for the whole directory again")
            assertNull(f.controller.state.value.liveQuery.search)
            assertEquals(listOf("one"), f.controller.state.value.livePage!!.channels.map { it.id })
        } finally { f.close() }
    }

    @Test fun favoritesFromAnotherFeedScanOnlySelectedFeedAndNeverExposeItsChannels() = runTest {
        val feeds = EngineRequests<String>()
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":["from-other-feed"]}"""
            else -> { val feed = request.url.parameters["connection_id"] ?: "m3u:1"; feeds += feed
                if (request.url.parameters["offset"] == "100") feedPage(feed, "two") else feedPage(feed, "one", next = "100") }
        } }
        try {
            f.controller.mutable.value = f.controller.state.value.copy(livePage = LivePage(channels = emptyList(), groups = emptyList(), connections = connections(), complete = true, availability = Availability.UNSUPPORTED))
            f.controller.filterLiveFavorites(); advanceUntilIdle()
            assertEquals(listOf("m3u:1", "m3u:1"), feeds); assertTrue(f.controller.state.value.livePage!!.complete)
            assertTrue(f.controller.state.value.livePage!!.channels.none { it.id in f.controller.state.value.liveFavorites })
            assertTrue(f.controller.state.value.livePage!!.channels.all { it.connection_id == "m3u:1" }); assertNull(f.controller.state.value.error)
        } finally { f.close() }
    }

    @Test fun lateGuideCannotPublishAfterSelectingADifferentFeed() = runTest {
        val old = CompletableDeferred<Unit>()
        val f = Fixture(this, testScheduler) { request -> when {
            request.url.encodedPath.endsWith("/favorites") -> """{"channel_ids":[]}"""
            request.url.encodedPath.contains("/one/guide") -> withContext(NonCancellable) { old.await(); guide("one") }
            request.url.encodedPath.endsWith("/guide") -> guide("three", false)
            else -> feedPage("xtream:2", "three")
        } }
        try {
            f.controller.mutable.value = f.controller.state.value.copy(livePage = LivePage(channels = listOf(channel("one")), groups = emptyList(), connections = connections(), complete = true, availability = Availability.UNSUPPORTED))
            f.controller.showLiveGuide("one"); advanceTimeBy(250); runCurrent()
            f.controller.selectLiveConnection("xtream:2"); runCurrent(); old.complete(Unit); advanceUntilIdle()
            assertFalse(f.controller.state.value.liveGuides.containsKey("one")); assertEquals("three", f.controller.state.value.liveGuideChannel)
        } finally { old.complete(Unit); f.close() }
    }

}
