package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.viptv.app.components.GoneArtwork
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.artFor
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.changeServer
import org.viptv.app.state.connect
import org.viptv.app.state.disconnect
import org.viptv.app.state.returnToServer
import org.viptv.app.state.signOut
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerArtworkTest {
    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Viewer : AutoCloseable {
        val clock = ControllerClock()
        var lateRow: CompletableDeferred<Unit>? = null
        var newBoot: CompletableDeferred<Unit>? = null
        val controller = ApplicationController(clock.scope, NoSession, remoteFactory = { origin, store ->
            RemoteConnection(origin, store, clock.server { answer(this, origin, it) }, browserMode = false, preferV4 = true)
        })
        val cards get() = controller.state.value.home?.rows.orEmpty().flatMap { it.cards }

        fun offered(cards: List<Card> = this.cards) = cards.flatMap { it.artFor(PictureFrame.Wide) }.map { it.url }
        fun signIn(server: String) { controller.connect(server, "", ""); clock.settle() }
        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }.also { clock.settle() }
        override fun close() { controller.disconnect(); clock.close() }

        private suspend fun answer(scope: MockRequestHandleScope, origin: String, request: HttpRequestData): HttpResponseData = with(scope) {
            when (request.url.encodedPath) {
                "/api/v4/boot" -> {
                    if (origin == NEW) newBoot?.await()
                    json(boot(origin))
                }
                "/api/v4/profiles/12/home/rows" -> {
                    if (origin == OLD) lateRow?.await()
                    json(buildJsonObject {
                        put("rows", JsonArray(listOf(row(origin, "orchard")))); putJsonArray("origins") {}
                        put("next_offset", JsonNull); put("total_rows", 2); put("complete", true); put("revisions", revisions)
                    })
                }
                else -> json(JsonObject(emptyMap()), HttpStatusCode.NotFound)
            }
        }

        private fun boot(origin: String) = buildJsonObject {
            put("contract_version", 4)
            putJsonObject("identity") {
                put("profiles", JsonArray(listOf(buildJsonObject { put("id", "12"); put("name", "Preview") })))
                put("profile_id", "12")
            }
            put("revisions", revisions); putJsonArray("origins") {}; putJsonArray("saved_ids") {}
            putJsonObject("home_shell") {
                put("scope", Json.encodeToJsonElement(Scope("server", "owner", "12", 1))); put("revision", 1); put("complete", true)
                putJsonArray("featured") {}; put("rows", JsonArray(listOf(row(origin, "ferry")))); put("next_row_offset", 1)
            }
        }

        private fun row(origin: String, show: String): JsonObject {
            val card = Card(MediaIdentity("$show:1:4", "series", emptyList(), EpisodeCoordinates("aired", 1, 4)), provider_id = "fixture",
                title = show, badges = emptyList(), landscape = "/api/images/$show/still", parent_identity = MediaIdentity(show, "series", emptyList()))
            val named = Json.encodeToJsonElement(card).jsonObject +
                (if (origin == OLD) mapOf("background" to JsonPrimitive("/api/images/$show/background")) else emptyMap())
            val row = HomeRow(id = "row-$show", title = show, provider_id = "fixture", state = RowState.READY, cards = emptyList())
            return JsonObject(Json.encodeToJsonElement(row).jsonObject + ("cards" to JsonArray(listOf(JsonObject(named)))))
        }

        private val revisions = JsonObject(listOf("library", "configuration", "addons", "policy", "preferences", "profiles", "home")
            .associateWith { JsonPrimitive("1") })

        private fun MockRequestHandleScope.json(body: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(body.toString(), status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private fun pictures(server: String, show: String, vararg names: String) = names.map { "$server/api/images/$show/$it" }
    private val everyOldPicture = pictures(OLD, "ferry", "still", "background") + pictures(OLD, "orchard", "still", "background")
    private val everyNewPicture = pictures(NEW, "ferry", "still") + pictures(NEW, "orchard", "still")

    @Test fun afterChangeServerNoCardOffersThePicturesOfTheOldServer() = Viewer().use { app ->
        app.lateRow = CompletableDeferred()
        app.signIn(OLD)
        val card = app.cards.single()
        assertEquals(pictures(OLD, "ferry", "still", "background"), app.offered())
        GoneArtwork.record(card.landscape)

        app.does { changeServer() }
        assertEquals(pictures(OLD, "ferry", "still"), app.offered(listOf(card)), "the background is forgotten, and so is the 404 of the still")
        app.newBoot = CompletableDeferred()
        app.signIn(NEW)
        app.lateRow!!.complete(Unit); app.clock.settle()
        app.newBoot!!.complete(Unit); app.clock.settle()
        assertEquals(everyNewPicture, app.offered(), "an old answer that arrives during the sign-in teaches the new server nothing")
    }

    @Test fun afterSigningOutNoCardOffersThePicturesOfTheOldServer() = Viewer().use { app ->
        app.signIn(OLD)
        assertEquals(everyOldPicture, app.offered())
        val cards = app.cards
        GoneArtwork.record(cards.first().landscape)
        assertTrue(GoneArtwork.contains(cards.first().landscape))

        app.does { signOut() }
        assertFalse(GoneArtwork.contains(cards.first().landscape))
        assertEquals(everyOldPicture.filter { it.endsWith("still") }, app.offered(cards))
        app.signIn(NEW)
        assertEquals(everyNewPicture, app.offered())
    }

    @Test fun goingBackToTheOldServerBringsItsBackgroundsBack() = Viewer().use { app ->
        app.signIn(OLD)
        app.does { changeServer() }
        app.does { returnToServer() }
        assertEquals(everyOldPicture, app.offered())
    }

    private companion object {
        const val OLD = "https://old.example"
        const val NEW = "https://new.example"
    }
}
