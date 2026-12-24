package org.viptv.app

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Freshness
import org.viptv.app.state.Screen
import org.viptv.app.state.freshen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SettingsMovedWithTheLibraryTest {
    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val known = listOf("library", "configuration", "addons", "policy", "preferences", "profiles", "home").associateWith { "1" }
    private val oldPreferences = PreferencesSnapshot(1, ProfilePreferences(skip_intros = true))
    private val newPreferences = PreferencesSnapshot(2, ProfilePreferences(skip_intros = false))
    private val oldHousehold = parentFixture(kids = false)
    private val newHousehold = parentFixture(kids = true)

    private fun cards(id: String) = listOf(Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture", title = id, badges = emptyList()))
    private val home = HomeSnapshot(Scope("server", "owner", "1", 1), 1, featured = emptyList(), complete = true, rows = listOf(
        HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = cards("before"))))

    private fun afterACheck(moved: Set<String>, settings: Map<String, JsonElement>): ApplicationState = ControllerClock().use { clock ->
        val time = TestTimeSource()
        val answer = buildJsonObject {
            put("revisions", JsonObject((known + moved.associateWith { "2" }).mapValues { JsonPrimitive(it.value) }))
            put("origins", JsonArray(emptyList()))
            if ("library" in moved) {
                put("continue_cards", Json.encodeToJsonElement(cards("after"))); put("continue_has_more", false)
                put("favorites_cards", JsonArray(emptyList())); put("saved_ids", JsonArray(emptyList()))
            }
            settings.forEach { (key, value) -> put(key, value) }
        }
        val controller = ApplicationController(clock.scope, NoSession, freshness = Freshness(time))
        controller.connection = RemoteConnection("https://watch.example", NoSession, clock.server { request ->
            val sync = request.url.encodedPath == "/api/v4/profiles/1/sync"
            respond(if (sync) answer.toString() else "{}", if (sync) HttpStatusCode.OK else HttpStatusCode.NotFound,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = false).also { it.v4Supported = true }
        controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "1", home = home,
            preferences = oldPreferences, profileManagement = oldHousehold, profiles = oldHousehold.cards())
        controller.freshness.homeBuilt(known)
        time += 3.seconds
        clock.act { controller.freshen() }
        controller.state.value
    }

    private val preferences = "preferences" to Json.encodeToJsonElement(newPreferences)
    private val household = "profile_management" to Json.encodeToJsonElement(newHousehold)

    private fun ApplicationState.continueWatching() = home!!.rows.single { it.id == "continue" }.cards.single().title

    @Test fun changedPreferencesArriveWithOrWithoutAChangedLibrary() {
        for (moved in listOf(setOf("preferences"), setOf("library", "preferences"))) {
            val state = afterACheck(moved, mapOf(preferences))
            assertEquals(newPreferences, state.preferences, "$moved")
            assertEquals(oldHousehold, state.profileManagement, "$moved")
            assertEquals(if ("library" in moved) "after" else "before", state.continueWatching(), "$moved")
        }
    }

    @Test fun aChangedHouseholdArrivesWithOrWithoutAChangedLibrary() {
        for (moved in listOf(setOf("profiles"), setOf("library", "profiles"))) {
            val state = afterACheck(moved, mapOf(household))
            assertEquals(newHousehold, state.profileManagement, "$moved")
            assertEquals(newHousehold.cards(), state.profiles, "$moved")
            assertEquals(oldPreferences, state.preferences, "$moved")
        }
    }

    @Test fun everythingThatMovedAtOnceArrives() {
        val state = afterACheck(setOf("library", "preferences", "profiles"), mapOf(preferences, household))
        assertEquals(newPreferences, state.preferences)
        assertEquals(newHousehold, state.profileManagement)
        assertEquals("after", state.continueWatching())
    }
}
