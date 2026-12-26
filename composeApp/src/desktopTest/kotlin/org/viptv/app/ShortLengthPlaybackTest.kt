package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.configureTransport
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.mediaProgress
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.leavingInEndCredits
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.saveProgress
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

class ShortLengthPlaybackTest {
    private data class Saved(val positionMillis: Long, val durationMillis: Long, val ended: Boolean)

    private val film = Card(MediaIdentity("made-up-film", "movie", emptyList()), provider_id = "addon:1", title = "Made-up film", badges = emptyList())
    private val direct = PlaybackInput("direct", "https://media.example/film.mkv", profileId = "1")
    private val gateway = PlaybackInput("gateway", "https://media.example/index.m3u8", profileId = "1", durationMillis = FORTY_MINUTES)
    private val file = PlaybackInput("file", "https://media.example/film.mkv", profileId = "1", durationMillis = FORTY_MINUTES)

    @Test fun theMiddleOfAFilmIsSavedAsItsPlaceAndOnlyTheRealEndFinishesIt() {
        for ((input, own) in listOf(direct to { _: Long -> FORTY_MINUTES }, gateway to { position: Long -> position + 30_000 })) watching(input) { saves ->
            observePlaybackFor(input, input.mediaProgress(FIFTY_MINUTES, own(FIFTY_MINUTES)))
            assertFalse(leavingInEndCredits(), input.id)
            saveProgress(false)?.join()
            assertEquals(Saved(FIFTY_MINUTES, 0, ended = false), saves.last(), input.id)
            observePlaybackFor(input, input.mediaProgress(HUNDRED_MINUTES, own(HUNDRED_MINUTES)))
            observePlaybackFor(input, PlayerFact.Status("Ended"))
            progressJob?.join()
            assertEquals(Saved(HUNDRED_MINUTES, 0, ended = true), saves.last(), input.id)
        }
    }

    @Test fun aFileThatKnowsItsRealLengthFinishesInItsOwnCredits() = watching(file) { saves ->
        for ((position, finished) in listOf(FORTY_MINUTES to false, HUNDRED_MINUTES * 9 / 10 to true)) {
            observePlaybackFor(file, file.mediaProgress(position, HUNDRED_MINUTES))
            assertEquals(finished, leavingInEndCredits())
            saveProgress(false)?.join()
            assertEquals(Saved(if (finished) HUNDRED_MINUTES else position, HUNDRED_MINUTES, finished), saves.last())
        }
    }

    private fun watching(input: PlaybackInput, test: suspend ApplicationController.(EngineRequests<Saved>) -> Unit) = runBlocking {
        val saves = EngineRequests<Saved>()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/api/profiles/1/progress") {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val record = body.getValue("record").jsonObject
                saves += Saved(record.getValue("position_millis").jsonPrimitive.long, record.getValue("duration_millis").jsonPrimitive.long,
                    body.getValue("ended").jsonPrimitive.boolean)
            }
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", client = client, browserMode = false)
        try {
            ApplicationController(this).apply {
                connection = remote
                mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "1", playback = input, sourceTitle = film)
                test(saves)
            }
            assertTrue(saves.isNotEmpty())
        } finally { remote.close() }
    }

    private companion object {
        const val FORTY_MINUTES = 2_400_000L
        const val FIFTY_MINUTES = 3_000_000L
        const val HUNDRED_MINUTES = 6_000_000L
    }
}
