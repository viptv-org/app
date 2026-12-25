package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.SubtitleStyleSetting
import kotlin.test.*

class RemotePreferencesTest {
    @Test fun defaultFieldsAreSentWithTheDisplayedRevision() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            assertEquals("/api/profiles/12/preferences", request.url.encodedPath)
            assertEquals(HttpMethod.Put, request.method)
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            assertEquals(7, body.getValue("revision").jsonPrimitive.int)
            val preferences = body.getValue("preferences").jsonObject
            assertTrue(preferences.getValue("subtitles_enabled").jsonPrimitive.boolean)
            assertEquals("ask", preferences.getValue("source_selection").jsonPrimitive.content)
            assertEquals("fr", preferences.getValue("preferred_audio_language").jsonPrimitive.content)
            respond(buildJsonObject { put("revision", 8); put("preferences", preferences) }.toString(),
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSession, client, browserMode = false)
        try {
            val result = remote.updateProfilePreferences("12", 7, ProfilePreferences(preferred_audio_language = "fr"))
            assertEquals(8, result.revision)
            assertEquals("fr", result.preferences.preferred_audio_language)
        } finally { remote.close() }
    }

    private val storedKeys = setOf("preferred_audio_language", "preferred_subtitle_language", "subtitles_enabled", "source_selection",
        "max_quality_height", "subtitle_font_scale", "subtitle_text_color", "subtitle_background_color", "hdr_preference", "subtitle_mode",
        "next_episode_button", "skip_intros", "skip_credits", "remembered_source_reuse", "match_frame_rate")

    /** Refuses a save with a key it doesn't know, as the server does. */
    private fun strictServer(keys: Set<String>, stored: MutableMap<String, JsonElement>, refused: MutableList<Set<String>>) =
        HttpClient(MockEngine { request ->
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (request.method == HttpMethod.Put) {
                val sent = Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("preferences").jsonObject
                (sent.keys - keys).takeIf { it.isNotEmpty() }?.let {
                    refused += it
                    return@MockEngine respond("""{"error":"unknown field `${it.first()}`"}""", HttpStatusCode.BadRequest, json)
                }
                stored.clear(); stored.putAll(sent)
            }
            respond(buildJsonObject { put("revision", 8); put("preferences", JsonObject(stored)) }.toString(), headers = json)
        }) { configureTransport() }

    @Test fun savingASizeSendsEdgeStyleAndLiftOnlyToAServerThatSentThem() = runBlocking {
        val style = mapOf("subtitle_edge_style" to JsonPrimitive("shadow"), "subtitle_lift" to JsonPrimitive(10))
        val old = mapOf("subtitles_enabled" to JsonPrimitive(true), "subtitle_background_color" to JsonPrimitive("#B3000000"),
            "skip_credits" to JsonPrimitive(true))
        for (newer in listOf(false, true)) {
            val stored = (if (newer) old + style else old).toMutableMap<String, JsonElement>()
            val refused = mutableListOf<Set<String>>()
            val remote = RemoteConnection("https://watch.example", NoSession,
                strictServer(if (newer) storedKeys + style.keys else storedKeys, stored, refused), browserMode = false)
            try {
                val loaded = remote.profilePreferences("12").preferences
                val saved = remote.updateProfilePreferences("12", 8,
                    SubtitleStyleSetting.Size.choose(loaded, "Large")).preferences
                assertEquals(emptyList(), refused)
                assertEquals(1.25, saved.subtitle_font_scale)
                assertEquals("#B3000000", saved.subtitle_background_color)
                assertEquals(if (newer) style else emptyMap(), stored.filterKeys(style::containsKey))
            } finally { remote.close() }
        }
    }

    @Test fun anAnswerWithKeysThisAppDoesNotKnowIsStillRead() = runBlocking {
        val remote = RemoteConnection("https://watch.example", NoSession, HttpClient(MockEngine {
            respond("""{"revision":4,"preferences":{"subtitles_enabled":true,"subtitle_font_scale":1.25,"subtitle_edge_style":"shadow",
                "subtitle_lift":10,"a_key_from_a_newer_server":{"nested":[1]}}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
        try {
            val read = remote.profilePreferences("12")
            assertEquals(4L to 1.25, read.revision to read.preferences.subtitle_font_scale)
        } finally { remote.close() }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
}
