package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ParentTitlesTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private fun card(id: String = "tt123") = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "addon:7", title = "A title", badges = emptyList())
    private fun controller(scope: CoroutineScope, browser: Boolean = true, handle: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): ApplicationController {
        val client = HttpClient(MockEngine(handle)) { configureTransport() }
        return ApplicationController(scope, store).also {
            it.connection = RemoteConnection("https://watch.example", store, client, browserMode = browser)
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1", parentSettings = parentFixture(kids = true))
        }
    }

    @Test fun nativeSessionsApproveAndRevokeTitlesThroughFakeHost() = runBlocking<Unit> {
        val row = ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(card(), true)))
        val writes = EngineRequests<Pair<String, JsonObject>>()
        val controller = controller(this, browser = false) { request ->
            val result = when {
                request.url.encodedPath == "/api/parent/search" -> Json.encodeToString(ParentTitleSearch(listOf(row)))
                request.method == HttpMethod.Post -> {
                    writes += request.url.encodedPath to Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    "{\"approved\":true}"
                }
                else -> "{\"items\":[{\"id\":\"tt123\",\"type\":\"movie\",\"name\":\"A title\"}]}"
            }
            respond(result, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            controller.searchParentTitles("A title"); controller.job!!.join()
            controller.approveParentTitle(row.id, row.items.single().card); controller.job!!.join()
            controller.revokeParentTitle(controller.state.value.parentTitles!!.approved.single()); controller.job!!.join()
            assertEquals(listOf("/api/profiles/2/approvals", "/api/profiles/2/approvals"), writes.map { it.first })
            assertEquals(true, writes[0].second["approved"]!!.jsonPrimitive.boolean)
            assertEquals(false, writes[1].second["approved"]!!.jsonPrimitive.boolean)
            assertEquals("tt123", writes[1].second["id"]!!.jsonPrimitive.content)
            assertNull(controller.state.value.error)
        } finally { controller.connection?.close() }
    }

    @Test fun typedSearchKeepsProviderRowsAndApprovalSendsOnlyTrustedSelector() = runBlocking<Unit> {
        val row = ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(card(), true)))
        var write: JsonObject? = null
        val controller = controller(this) { request ->
            val result = when {
                request.url.encodedPath == "/api/parent/search" -> {
                    assertEquals("a & b", request.url.parameters["query"])
                    assertEquals("2", request.url.parameters["profile_id"])
                    Json.encodeToString(ParentTitleSearch(listOf(row)))
                }
                request.method == HttpMethod.Post -> {
                    assertEquals("/api/profiles/2/approvals", request.url.encodedPath)
                    write = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    "{\"approved\":true}"
                }
                else -> if (write != null) """{"items":[{"id":"tt123","type":"movie","name":"A title","metadata_provider_id":"stremio","approval_supported":true}]}""" else "{\"items\":[]}"
            }
            respond(result, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            controller.searchParentTitles(" a & b "); controller.job!!.join()
            assertEquals(row, controller.state.value.parentTitles!!.rows.single())
            controller.approveParentTitle(row.id, row.items.single().card); controller.job!!.join()
            assertEquals(setOf("type", "id", "approved", "metadata_provider_id", "metadata_addon_id"), write!!.keys)
            assertEquals(7, write!!["metadata_addon_id"]!!.jsonPrimitive.int)
            assertEquals("stremio", write!!["metadata_provider_id"]!!.jsonPrimitive.content)
            assertEquals("tt123", controller.state.value.parentTitles!!.approved.single().id)
        } finally { controller.connection?.close() }
    }

    @Test fun askingAgainAfterAFailedLoadReadsBothListsAndKeepsTheSearch() = runBlocking<Unit> {
        val rows = listOf(ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(card(), true))))
        var down = true
        val controller = controller(this) { request ->
            if (down) respond("{}", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "application/json"))
            else respond(if (request.url.encodedPath.endsWith("/blocked")) """{"items":[{"id":"tt9","type":"series","name":"A show"}]}"""
                else """{"items":[{"id":"tt123","type":"movie","name":"A title"}]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            assertFalse(controller.state.value.parentTitles!!.loaded); assertNotNull(controller.state.value.error)
            controller.updateState { it.copy(parentTitles = it.parentTitles!!.copy(query = "A title", searched = true, rows = rows)) }
            down = false
            controller.reloadParentTitles(); controller.job!!.join()
            val titles = controller.state.value.parentTitles!!
            assertTrue(titles.loaded && titles.blockedLoaded); assertNull(controller.state.value.error)
            assertEquals(listOf("tt123"), titles.approved.map { it.id }); assertEquals(listOf("tt9"), titles.blocked.map { it.id })
            assertEquals("A title", titles.query); assertTrue(titles.searched); assertEquals(rows, titles.rows)
        } finally { controller.connection?.close() }
    }

    @Test fun unsupportedSearchResultCannotDispatchApproval() = runBlocking<Unit> {
        var calls = 0
        val controller = controller(this) { calls++; error("No request expected") }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child", rows = listOf(
            ParentTitleRow("private", "Private addon", "stremio", 7, items = listOf(ParentTitleItem(card("private:1"), false, "Unsupported private title"))))))
        try {
            controller.approveParentTitle("private", card("private:1")); controller.job!!.join()
            assertEquals(0, calls); assertContains(controller.state.value.error.orEmpty(), "Unsupported")
        } finally { controller.connection?.close() }
    }

    @Test fun legacyApprovalCanBeRemovedWithoutInventedProviderAndClearsCurrentContentBeforeRequest() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var write: JsonObject? = null
        val controller = controller(this) { request ->
            if (request.method == HttpMethod.Post) {
                write = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                started.complete(Unit); release.await()
                respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
            } else respond("{\"items\":[]}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        controller.mutable.value = controller.mutable.value.copy(selectedProfile = "2", results = listOf(card()),
            parentTitles = ParentTitlesState("2", "Child", approved = listOf(ApprovedTitle("legacy:1", "movie")), loaded = true))
        try {
            controller.revokeParentTitle(ApprovedTitle("legacy:1", "movie")); started.await()
            assertTrue(controller.state.value.results.isEmpty()); assertTrue(controller.state.value.policyRefreshNeeded)
            release.complete(Unit); controller.job!!.join()
            assertEquals(setOf("type", "id", "approved"), write!!.keys)
            assertFalse(write!!["approved"]!!.jsonPrimitive.boolean)
            assertTrue(controller.state.value.parentTitles!!.approved.isEmpty())
        } finally { release.complete(Unit); controller.connection?.close() }
    }

    @Test fun expiredParentGrantClearsPrivilegedSearchResults() = runBlocking<Unit> {
        val controller = controller(this) { request ->
            respond(if (request.url.encodedPath == "/api/profiles") Json.encodeToString(parentFixture(unlocked = false)) else "{}",
                if (request.url.encodedPath == "/api/profiles") HttpStatusCode.OK else HttpStatusCode.Forbidden,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child"))
        try {
            controller.searchParentTitles("title"); controller.job!!.join()
            assertNull(controller.state.value.parentTitles); assertContains(controller.state.value.error.orEmpty(), "Unlock")
        } finally { controller.connection?.close() }
    }

    @Test fun leavingSettingsCancelsLateParentResults() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val controller = controller(this) {
            started.complete(Unit)
            withContext(NonCancellable) { release.await() }
            respond("{\"rows\":[]}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child"))
        try {
            controller.searchParentTitles("late"); started.await(); val job = controller.job!!
            controller.navigate(Screen.Home); release.complete(Unit); job.join()
            assertNull(controller.state.value.parentTitles); assertEquals(Screen.Home, controller.state.value.screen)
        } finally { release.complete(Unit); controller.connection?.close() }
    }

    @Test fun approvalListLoadsBeyondFirstFiveHundredWithoutDroppingPriorRows() = runBlocking<Unit> {
        val offsets = EngineRequests<Int>()
        val controller = controller(this) { request ->
            if (request.url.encodedPath.endsWith("/blocked"))
                return@controller respond("{\"items\":[]}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
            val offset = request.url.parameters["offset"]!!.toInt(); offsets += offset
            respond(buildJsonObject { put("items", buildJsonArray {
                repeat(if (offset == 0) 500 else 1) { index -> add(buildJsonObject { put("type", "movie"); put("id", "tt${offset + index}") }) }
            }) }.toString(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            assertEquals(500, controller.state.value.parentTitles!!.nextOffset)
            controller.refreshApprovedTitles(true); controller.job!!.join()
            assertEquals(listOf(0, 500), offsets); assertEquals(501, controller.state.value.parentTitles!!.approved.size)
            assertNull(controller.state.value.parentTitles!!.nextOffset)
        } finally { controller.connection?.close() }
    }
    @Test fun privateRevokeUsesTheExactStoredAssertionsWithoutMetadataLookup() = runBlocking<Unit> {
        val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
        fun title(imdb: String) = card("private:one").copy(metadata_origin = origin,
            identity = MediaIdentity("private:one", "movie", listOf(ExternalId("imdb", imdb))))
        val first = ApprovedTitle("private:one", "movie", metadata_origin = origin, card = title("tt1"))
        val second = first.copy(card = title("tt2"))
        var writes = 0
        val controller = controller(this) { request ->
            if (request.method == HttpMethod.Post) {
                writes++
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                assertEquals(Json.encodeToJsonElement(origin), body["metadata_origin"])
                assertEquals("tt1", Json.decodeFromJsonElement<Card>(body["card"]!!).identity.ids.single().value)
                respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                if (request.url.encodedPath.endsWith("/blocked"))
                    return@controller respond("{\"items\":[]}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                assertEquals("/api/profiles/2/approvals", request.url.encodedPath)
                respond(buildJsonObject { put("items", Json.encodeToJsonElement(listOf(second))) }.toString(),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child", approved = listOf(first, second), loaded = true))
        try {
            controller.revokeParentTitle(first); controller.job!!.join()
            assertEquals(1, writes); assertEquals(listOf(second), controller.state.value.parentTitles!!.approved)
        } finally { controller.connection?.close() }
    }

    @Test fun aQueuedApprovalCannotAdoptANewerSameIdSearchResult() = runBlocking<Unit> {
        val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
        val old = card("private:one").copy(metadata_origin = origin, identity = MediaIdentity("private:one", "movie", listOf(ExternalId("imdb", "tt1"))))
        val next = old.copy(identity = old.identity.copy(ids = listOf(ExternalId("imdb", "tt2"))))
        var calls = 0
        val controller = controller(this) { calls++; error("No request expected") }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child", rows = listOf(
            ParentTitleRow("row", "Addon", "stremio", 7, items = listOf(ParentTitleItem(next, true))))))
        try {
            controller.approveParentTitle("row", old); controller.job!!.join()
            assertEquals(0, calls); assertContains(controller.state.value.error.orEmpty(), "Search for the title again")
        } finally { controller.connection?.close() }
    }

    @Test fun nativeSessionsBlockAndUnblockTitlesThroughFakeHost() = runBlocking<Unit> {
        val writes = EngineRequests<Pair<String, JsonObject>>()
        var blocked = listOf<BlockedTitle>()
        val controller = controller(this, browser = false) { request ->
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                request.method == HttpMethod.Post -> {
                    val value = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    writes += request.url.encodedPath to value
                    val id = value["id"]!!.jsonPrimitive.content
                    blocked = if (value["blocked"]!!.jsonPrimitive.boolean)
                        blocked + BlockedTitle(id, value["type"]!!.jsonPrimitive.content,
                            value["name"]?.jsonPrimitive?.contentOrNull, value["poster"]?.jsonPrimitive?.contentOrNull)
                    else blocked.filterNot { it.id == id }
                    respond("{\"blocked\":${value["blocked"]}}", headers = headers)
                }
                request.url.encodedPath.endsWith("/blocked") -> respond(
                    buildJsonObject { put("items", Json.encodeToJsonElement(blocked)) }.toString(), headers = headers)
                else -> respond("{\"items\":[]}", headers = headers)
            }
        }
        val selected = card().copy(title = "A title", poster = "https://images.example/a.jpg")
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            controller.blockParentTitle(selected); controller.job!!.join()
            assertEquals("/api/profiles/2/blocked" to buildJsonObject {
                put("type", "movie"); put("id", "tt123"); put("blocked", true)
                put("name", "A title"); put("poster", "https://images.example/a.jpg")
            }, writes.last())
            assertEquals(listOf("tt123"), controller.state.value.parentTitles!!.blocked.map { it.id })
            assertContains(controller.state.value.parentTitles!!.notice.orEmpty(), "is blocked for Child")
            controller.unblockParentTitle(controller.state.value.parentTitles!!.blocked.single()); controller.job!!.join()
            assertEquals("/api/profiles/2/blocked" to buildJsonObject { put("type", "movie"); put("id", "tt123"); put("blocked", false) }, writes.last())
            assertTrue(controller.state.value.parentTitles!!.blocked.isEmpty())
            assertNull(controller.state.value.error)
        } finally { controller.connection?.close() }
    }

    @Test fun blockedTitlesLoadBeyondTheFirstPageWithoutDroppingPriorRows() = runBlocking<Unit> {
        val blockedOffsets = EngineRequests<Int>()
        val controller = controller(this) { request ->
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            if (request.url.encodedPath.endsWith("/blocked")) {
                val offset = request.url.parameters["offset"]!!.toInt(); blockedOffsets += offset
                respond(buildJsonObject { put("items", buildJsonArray {
                    repeat(if (offset == 0) 500 else 1) { index -> add(buildJsonObject {
                        put("type", "movie"); put("id", "tt${offset + index}") }) }
                }) }.toString(), headers = headers)
            } else respond("{\"items\":[]}", headers = headers)
        }
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            assertEquals(500, controller.state.value.parentTitles!!.blockedNextOffset)
            controller.refreshBlockedTitles(true); controller.job!!.join()
            assertEquals(listOf(0, 500), blockedOffsets)
            assertEquals(501, controller.state.value.parentTitles!!.blocked.size)
            assertNull(controller.state.value.parentTitles!!.blockedNextOffset)
        } finally { controller.connection?.close() }
    }

    private fun blockedOf(item: ParentTitleItem): Boolean? =
        Json { encodeDefaults = true }.encodeToJsonElement(ParentTitleItem.serializer(), item).jsonObject["blocked"]?.jsonPrimitive?.booleanOrNull

    @Test fun searchRowsFollowBlocksAndUnblockNoticeFollowsReply() = runBlocking<Unit> {
        val show = Card(MediaIdentity("tt0409591", "series", emptyList()), provider_id = "addon:7", title = "Show", badges = emptyList())
        val season = Card(MediaIdentity("kitsu:11", "series", emptyList()), provider_id = "addon:7", title = "Season", badges = emptyList())
        var blocked = listOf<BlockedTitle>()
        fun searchReply(): String {
            val showBlocked = blocked.any { it.id == show.identity.id }
            val seasonBlocked = blocked.any { it.id == season.identity.id }
            return buildJsonObject {
                put("rows", buildJsonArray { add(buildJsonObject {
                    put("id", "addon-7"); put("title", "My addon"); put("provider_id", "stremio"); put("addon_id", 7)
                    put("items", buildJsonArray {
                        for ((card, covered) in listOf(season to (showBlocked || seasonBlocked), show to showBlocked))
                            add(buildJsonObject {
                                put("card", Json.encodeToJsonElement(card)); put("approval_supported", true); put("blocked", covered)
                            })
                    })
                }) })
                put("complete", true)
            }.toString()
        }
        val controller = controller(this) { request ->
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                request.url.encodedPath == "/api/parent/search" -> respond(searchReply(), headers = headers)
                request.method == HttpMethod.Post -> {
                    val value = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val id = value["id"]!!.jsonPrimitive.content
                    val kind = value["type"]!!.jsonPrimitive.content
                    val wanted = value["blocked"]!!.jsonPrimitive.boolean
                    blocked = if (wanted) blocked.filterNot { it.id == id } + BlockedTitle(id, kind, value["name"]?.jsonPrimitive?.contentOrNull)
                    else blocked.filterNot { it.id == id }
                    val still = when {
                        wanted -> true
                        id == show.identity.id -> false
                        id == season.identity.id -> blocked.any { it.id == show.identity.id }
                        else -> false
                    }
                    respond("{\"blocked\":$still}", headers = headers)
                }
                request.url.encodedPath.endsWith("/blocked") -> respond(
                    buildJsonObject { put("items", Json.encodeToJsonElement(blocked)) }.toString(), headers = headers)
                else -> respond("{\"items\":[]}", headers = headers)
            }
        }
        fun seasonRow() = controller.state.value.parentTitles!!.rows.single().items.single { it.card.identity.id == season.identity.id }
        try {
            controller.openParentTitles("2"); controller.job!!.join()
            controller.searchParentTitles("Season"); controller.job!!.join()
            assertEquals(false, blockedOf(seasonRow()))
            controller.blockParentTitle(show); controller.job!!.join()
            awaitState(what = "the season row follows its show's block") { blockedOf(seasonRow()) == true }
            assertContains(controller.state.value.parentTitles!!.notice.orEmpty(), "Show is blocked for Child")
            controller.blockParentTitle(season); controller.job!!.join()
            assertEquals(listOf(show.identity.id, season.identity.id).sorted(), controller.state.value.parentTitles!!.blocked.map { it.id }.sorted())
            controller.unblockParentTitle(controller.state.value.parentTitles!!.blocked.single { it.id == season.identity.id }); controller.job!!.join()
            assertContains(controller.state.value.parentTitles!!.notice.orEmpty(), "still hidden by another block")
            assertEquals(true, blockedOf(seasonRow()))
            controller.unblockParentTitle(controller.state.value.parentTitles!!.blocked.single { it.id == show.identity.id }); controller.job!!.join()
            assertContains(controller.state.value.parentTitles!!.notice.orEmpty(), "no longer blocked for Child")
            awaitState(what = "the season row follows its show's unblock") { blockedOf(seasonRow()) == false }
            assertNull(controller.state.value.error)
        } finally { controller.connection?.close() }
    }

    @Test fun blockShowsRowAndNoticeBeforeTheBackgroundSearchAnswers() = runBlocking<Unit> {
        val title = card("movie:1").copy(title = "A title")
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val headers = headersOf(HttpHeaders.ContentType, "application/json")
        val controller = controller(this) { request ->
            when {
                request.method == HttpMethod.Post -> respond("{}", headers = headers)
                request.url.encodedPath.endsWith("/blocked") -> respond(
                    buildJsonObject { put("items", Json.encodeToJsonElement(listOf(BlockedTitle("movie:1", "movie", "A title")))) }.toString(), headers = headers)
                request.url.encodedPath == "/api/parent/search" -> {
                    entered.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                    respond(Json.encodeToString(ParentTitleSearch(listOf(ParentTitleRow("addon-7", "My addon", "stremio", 7,
                        items = listOf(ParentTitleItem(title, true, blocked = true)))))), headers = headers)
                }
                else -> respond("{\"items\":[]}", headers = headers)
            }
        }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child", query = "Title",
            searched = true, loaded = true, blockedLoaded = true,
            rows = listOf(ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(title, true, blocked = false))))))
        try {
            controller.blockParentTitle(title); controller.job!!.join()
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            val shown = controller.state.value.parentTitles!!
            assertEquals("A title is blocked for Child.", shown.notice)
            assertEquals(listOf("movie:1"), shown.blocked.map { it.id })
            assertEquals(true, blockedOf(shown.rows.single().items.single()))
            assertNull(controller.state.value.error)
            assertFalse(gate.isCompleted)
            gate.complete(Unit)
            withTimeout(WAIT_TIMEOUT) { controller.parentSearchJob?.join() }
            assertEquals(true, blockedOf(controller.state.value.parentTitles!!.rows.single().items.single()))
            assertNull(controller.state.value.error)
        } finally { gate.complete(Unit); controller.connection?.close() }
    }

    @Test fun blockSurvivesABackgroundSearchFailureWithoutAnError() = runBlocking<Unit> {
        val title = card("movie:1").copy(title = "A title")
        val entered = CompletableDeferred<Unit>()
        val headers = headersOf(HttpHeaders.ContentType, "application/json")
        val controller = controller(this) { request ->
            when {
                request.method == HttpMethod.Post -> respond("{}", headers = headers)
                request.url.encodedPath.endsWith("/blocked") -> respond(
                    buildJsonObject { put("items", Json.encodeToJsonElement(listOf(BlockedTitle("movie:1", "movie", "A title")))) }.toString(), headers = headers)
                request.url.encodedPath == "/api/parent/search" -> {
                    entered.complete(Unit)
                    respond("{}", HttpStatusCode.InternalServerError, headers)
                }
                else -> respond("{\"items\":[]}", headers = headers)
            }
        }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child", query = "Title",
            searched = true, loaded = true, blockedLoaded = true,
            rows = listOf(ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(title, true, blocked = false))))))
        try {
            controller.blockParentTitle(title); controller.job!!.join()
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            withTimeout(WAIT_TIMEOUT) { controller.parentSearchJob?.join() }
            val shown = controller.state.value.parentTitles!!
            assertEquals("A title is blocked for Child.", shown.notice)
            assertEquals(listOf("movie:1"), shown.blocked.map { it.id })
            assertEquals(true, blockedOf(shown.rows.single().items.single()))
            assertNull(controller.state.value.error)
        } finally { controller.connection?.close() }
    }

    @Test fun aNewSearchDropsAnEarlierBackgroundSearchAnswer() = runBlocking<Unit> {
        val old = card("movie:old").copy(title = "Old title")
        val other = card("movie:other").copy(title = "Other title")
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val headers = headersOf(HttpHeaders.ContentType, "application/json")
        fun searchJson(card: Card, blocked: Boolean) = Json.encodeToString(ParentTitleSearch(listOf(
            ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(card, true, blocked = blocked))))))
        val controller = controller(this) { request ->
            when {
                request.method == HttpMethod.Post -> respond("{}", headers = headers)
                request.url.encodedPath.endsWith("/blocked") -> respond(
                    buildJsonObject { put("items", Json.encodeToJsonElement(listOf(BlockedTitle("movie:old", "movie", "Old title")))) }.toString(), headers = headers)
                request.url.encodedPath == "/api/parent/search" && request.url.parameters["query"] == "Old" -> {
                    entered.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                    respond(searchJson(old, true), headers = headers)
                }
                request.url.encodedPath == "/api/parent/search" -> respond(searchJson(other, false), headers = headers)
                else -> respond("{\"items\":[]}", headers = headers)
            }
        }
        controller.mutable.value = controller.mutable.value.copy(parentTitles = ParentTitlesState("2", "Child", query = "Old",
            searched = true, loaded = true, blockedLoaded = true,
            rows = listOf(ParentTitleRow("addon-7", "My addon", "stremio", 7, items = listOf(ParentTitleItem(old, true, blocked = false))))))
        try {
            controller.blockParentTitle(old); controller.job!!.join()
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            val held = controller.parentSearchJob
            controller.searchParentTitles("Other"); controller.job!!.join()
            assertEquals("Other", controller.state.value.parentTitles!!.query)
            assertEquals("movie:other", controller.state.value.parentTitles!!.rows.single().items.single().card.identity.id)
            gate.complete(Unit)
            withTimeout(WAIT_TIMEOUT) { held?.join() }
            assertEquals("Other", controller.state.value.parentTitles!!.query)
            assertEquals("movie:other", controller.state.value.parentTitles!!.rows.single().items.single().card.identity.id)
            assertNull(controller.state.value.error)
        } finally { gate.complete(Unit); controller.connection?.close() }
    }
}
