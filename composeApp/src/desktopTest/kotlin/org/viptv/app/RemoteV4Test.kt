package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.components.ShowBackgroundMemory
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card
import kotlin.test.*

class RemoteV4Test {
    private class MemorySessionStore(var saved: SavedRemoteSession? = null) : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = saved
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun clear() { saved = null }
    }

    @Test
    fun v4BootRestoresInSingleRttAndSupportsDeltaSyncBrowseAndDetail() = runBlocking {
        val paths = EngineRequests<String>()
        val browsed = EngineRequests<Pair<String?, String?>>()
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        val bootPayload = """
            {
              "contract_version": 4,
              "tokens": { "access_token": "acc-2", "refresh_token": "ref-2", "expires_in": 900, "session_id": "s1" },
              "identity": {
                "profile_id": "5",
                "role": "owner",
                "account": { "id": "1", "username": "chayce", "name": "Chayce" },
                "account_capabilities": { "manage_account": true, "manage_integrations": true, "manage_own_account": true }
              },
              "profile_management": {
                "profiles": [
                  { "id": "5", "name": "Main", "locked": false, "can_delete": false, "selection_requires_parent": false }
                ],
                "avatar_ids": [],
                "capabilities": {
                  "create": { "availability": "available" },
                  "rename": { "availability": "available" },
                  "delete": { "availability": "available" },
                  "avatar": { "availability": "available" },
                  "profile_pin": { "availability": "available" },
                  "parent_unlock": { "availability": "available" }
                },
                "parent": { "pin_configured": false, "unlocked": false, "restricted": false }
              },
              "revisions": { "library": "10", "configuration": "2", "addons": "abc", "policy": "0", "preferences": "1", "profiles": "1" },
              "discovery_summary": {
                "media_types": ["movie", "series"],
                "calendar_available": true,
                "discovery_available": true,
                "search_available": true,
                "home_genres": ["Action", "Sci-Fi"]
              },
              "saved_ids": ["movie:tt0800369"],
              "continue_has_more": false,
              "origins": [
                { "provider_id": "stremio", "connection_id": "addon:10", "incarnation": "inc1" }
              ],
              "home_shell": {
                "scope": { "connection_id": "server", "account_id": "1", "profile_id": "5", "revision": 2 },
                "revision": 12,
                "complete": true,
                "featured": [
                  { "identity": { "kind": "movie", "id": "tt0800369" }, "o": 0, "provider_id": "addon:10", "title": "Thor" }
                ],
                "rows": [
                  {
                    "id": "favorites",
                    "title": "My List",
                    "provider_id": "library",
                    "state": "Ready",
                    "cards": [
                      { "identity": { "kind": "movie", "id": "tt0800369" }, "o": 0, "provider_id": "addon:10", "title": "Thor" }
                    ]
                  }
                ],
                "next_row_offset": null
              }
            }
        """.trimIndent()

        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            paths += "${request.method.value} $path"
            when {
                path == "/api/v4/boot" -> respond(bootPayload, HttpStatusCode.OK, jsonHeaders)
                path == "/api/v4/profiles/5/sync" -> respond("", HttpStatusCode.NoContent)
                path == "/api/v4/profiles/5/browse" -> {
                    browsed += request.url.parameters["catalog"] to request.url.parameters["addon_id"]
                    val hasEtag = request.url.parameters["controls_etag"] == "etag-m"
                    val controlsField = if (hasEtag) "" else """
                        "controls": {
                          "provider_id": "stremio",
                          "media_types": ["movie", "series"],
                          "controls": [{ "id": "genre", "label": "Genre", "kind": "SingleChoice", "required": false, "choices": ["Action", "Comedy"] }],
                          "catalogs": [],
                          "discovery": { "availability": "Available" },
                          "search": { "availability": "Available" },
                          "filters": { "availability": "Available" },
                          "calendar": { "availability": "Available" }
                        },
                    """.trimIndent()
                    respond(
                        """{ $controlsField "controls_etag": "etag-m", "cards": [{ "identity": { "kind": "movie", "id": "tt0800369" }, "o": 0, "provider_id": "addon:10", "title": "Thor" }], "origins": [{ "provider_id": "stremio", "connection_id": "addon:10", "incarnation": "inc1" }], "complete": true }""",
                        HttpStatusCode.OK,
                        jsonHeaders,
                    )
                }
                path == "/api/v4/profiles/5/detail/movie/tt0800369" -> respond(
                    """{ "item": { "identity": { "kind": "movie", "id": "tt0800369" }, "o": 0, "provider_id": "addon:10", "title": "Thor" }, "seasons": [], "episodes": [], "recommendations": [], "recommendations_deferred": true, "is_anime": false, "origins": [{ "provider_id": "stremio", "connection_id": "addon:10", "incarnation": "inc1" }] }""",
                    HttpStatusCode.OK,
                    jsonHeaders,
                )
                else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
            }
        }) { configureTransport() }

        val store = MemorySessionStore(SavedRemoteSession("https://beta-viptv.syek.tech", "ref-1", "s1"))
        val remote = RemoteConnection("https://beta-viptv.syek.tech", store, client, browserMode = false, preferV4 = true)
        val boot = remote.restore(store.saved!!)

        // 1-RTT cold start: ONLY POST /api/v4/boot (no separate /device/refresh or /bootstrap)!
        assertEquals(listOf("POST /api/v4/boot"), paths)
        assertTrue(remote.v4Supported)
        assertEquals("5", boot.selected)
        assertEquals(false, remote.v4ContinueHasMore["5"])
        assertEquals(listOf("Action", "Sci-Fi"), remote.v4DiscoverySummary?.homeGenres)
        assertEquals("addon:10", boot.home?.featured?.firstOrNull()?.metadata_origin?.connection_id)
        assertEquals("ref-2", store.saved?.refreshToken)

        // 204 No Content sync
        val sync = remote.syncV4("5", boot.revisions)
        assertEquals(V4SyncResult.Unchanged, sync)

        // 1-RTT browse + cached controls_etag
        val b1 = remote.browseV4("5", BrowseQuery(type = "movie"))
        assertNotNull(b1.controls)
        assertEquals(listOf("Action", "Comedy"), b1.controls.controls.first().choices.map { it.label })
        assertEquals(1, b1.page.cards.size)
        val b2 = remote.browseV4("5", BrowseQuery(type = "movie", skip = 24))
        assertNotNull(b2.controls)
        remote.browseV4("5", BrowseQuery(type = "movie", catalog = "top", addon_id = 10))
        assertEquals(listOf(null to null, null to null, "top" to "10"), browsed.toList(), "a list names the add-on it belongs to")

        // 1-RTT detail with deferred recommendations
        val det = remote.detailV4("5", b1.page.cards.first())
        assertTrue(det.recommendationsDeferred)
        assertEquals("Thor", det.detail.detail.item.title)
        remote.close()
    }


    @Test
    fun compactV4EpisodeIdentityWithoutOrderDecodesAsAired() {
        val compact = Json.parseToJsonElement(
            """{"identity":{"id":"tt1:3:9","kind":"series","episode":{"season":3,"episode":9}},"provider_id":"stremio","title":"Episode 9"}"""
        ).jsonObject
        val card = Json { ignoreUnknownKeys = true }.decodeFromJsonElement<Card>(
            hydrateV4CardJson(compact, emptyList(), ShowBackgroundMemory())
        )
        assertEquals("aired", card.identity.episode?.order)
        assertEquals(3L, card.identity.episode?.season)
        assertEquals(9L, card.identity.episode?.episode)
        assertEquals(emptyList(), card.identity.ids)
        assertEquals(emptyList(), card.badges)
    }

    @Test
    fun aBackendWithoutV4RestoresThroughTheLegacyRoutesAndIsProbedOnce() = runBlocking {
        val paths = EngineRequests<String>()
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            paths += "${request.method.value} $path"
            when (path) {
                "/api/auth/device/refresh" -> respond(
                    """{"access_token":"acc-2","refresh_token":"ref-2","session_id":"s1"}""", HttpStatusCode.OK, jsonHeaders)
                "/api/bootstrap" -> respond(
                    """{"identity":{"profiles":[{"id":"5","name":"Main"}],"profile_id":"5"},"home":null}""", HttpStatusCode.OK, jsonHeaders)
                else -> respond("""{"error":"API route not found"}""", HttpStatusCode.NotFound, jsonHeaders)
            }
        }) { configureTransport() }

        val store = MemorySessionStore(SavedRemoteSession("https://watch.example", "ref-1", "s1"))
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false, preferV4 = true)
        val boot = remote.restore(store.saved!!)
        remote.bootstrap()

        assertEquals(
            listOf("POST /api/v4/boot", "POST /api/auth/device/refresh", "GET /api/bootstrap", "GET /api/bootstrap"),
            paths.snapshot())
        assertFalse(remote.v4Supported)
        assertEquals("5", boot.selected)
        assertEquals("ref-2", store.saved?.refreshToken)
        remote.close()
    }

    @Test
    fun continueHasMoreIsKeptForEachProfile() = runBlocking {
        var current = "5"
        val hasMore = mutableMapOf("5" to true, "6" to false)
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        fun bootJson(profile: String, more: Boolean?) = buildJsonObject {
            put("contract_version", 4)
            put("identity", buildJsonObject {
                put("profile_id", profile)
                put("profiles", buildJsonArray {
                    add(buildJsonObject { put("id", "5"); put("name", "Five") })
                    add(buildJsonObject { put("id", "6"); put("name", "Six") })
                })
            })
            put("saved_ids", JsonArray(emptyList()))
            put("origins", JsonArray(emptyList()))
            if (more != null) put("continue_has_more", more)
        }.toString()
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/auth/profile" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    current = body.getValue("profile_id").jsonPrimitive.content
                    respond("{}", HttpStatusCode.OK, jsonHeaders)
                }
                "/api/v4/boot" -> respond(bootJson(current, hasMore[current]), HttpStatusCode.OK, jsonHeaders)
                else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
            }
        }) { configureTransport() }
        val store = MemorySessionStore(SavedRemoteSession("https://watch.example", "ref-1", "s1"))
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false, preferV4 = true)
        try {
            remote.restore(store.saved!!)
            assertEquals(true, remote.v4ContinueHasMore["5"])
            remote.switchProfile("6")
            remote.bootstrap()
            assertEquals(false, remote.v4ContinueHasMore["6"])
            assertEquals(true, remote.v4ContinueHasMore["5"], "the other profile keeps its own answer")
            hasMore.remove("6")
            remote.bootstrap()
            assertNull(remote.v4ContinueHasMore["6"], "a boot without the flag clears that profile's entry")
            assertEquals(true, remote.v4ContinueHasMore["5"], "and leaves the other profile's entry")
            remote.switchProfile("5")
            remote.bootstrap()
            assertEquals(true, remote.v4ContinueHasMore["5"])
        } finally { remote.close() }
    }
}
