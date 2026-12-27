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
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.components.isWatched
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.player.BufferedRange
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.mediaProgress
import org.viptv.app.player.observed
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.leavingInEndCredits
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.saveProgress
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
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

    private enum class Sign { Index, Buffer, Clock }

    private val lastStretch = listOf(FORTY_MINUTES * 85 / 100, FORTY_MINUTES * 95 / 100, FORTY_MINUTES, FORTY_MINUTES + 5_000, FORTY_MINUTES + 50_000)

    private fun Sign.disprovesAt(place: Long) = when (this) {
        Sign.Index -> true
        Sign.Buffer -> place + AHEAD > FORTY_MINUTES + 15_000
        Sign.Clock -> place > FORTY_MINUTES + 30_000
    }

    private fun PlaybackInput.playsAt(place: Long, sign: Sign, report: (PlayerFact) -> Unit) {
        if (sign == Sign.Buffer) report(PlayerFact.Buffered(listOf(BufferedRange(0, place + AHEAD))))
        for (position in listOf(place - 500, place)) report(mediaProgress(position, if (sign == Sign.Index) HUNDRED_MINUTES else FORTY_MINUTES))
    }

    private fun everyCase(check: (Sign, Long, PlaybackInput, String) -> Unit) {
        for (sign in Sign.entries) for (place in lastStretch) for (listed in listOf(null, FORTY_MINUTES))
            check(sign, place, PlaybackInput("film", "https://media.example/film.mkv", profileId = "1", durationMillis = listed), "$sign at $place, listed $listed")
    }

    @Test fun aSkipForwardInTheLastStretchOfAWrongLengthNeverGoesBack() = everyCase { sign, place, input, case ->
        val player = TvPlayerState(input, emptyList(), TvPlayerScene.Controls)
        input.playsAt(place, sign) { player.observe(input.observed(it)) }
        var landed: PlayerCommand? = null
        player.skip(10_000) { landed = it }
        val expected = if (sign.disprovesAt(place)) place + 10_000 else (place + 10_000).coerceAtMost(maxOf(place, FORTY_MINUTES))
        assertEquals(PlayerCommand.Seek(expected), landed, case)
    }

    @Test fun aWrongLengthNeitherFinishesTheFilmNorIsSaved() = everyCase { sign, place, input, case ->
        if (sign.disprovesAt(place)) watching(input) { saves ->
            input.playsAt(place, sign) { observePlaybackFor(input, it) }
            assertFalse(leavingInEndCredits(), case)
            progressJob?.join()
            saveProgress(false)?.join()
            assertEquals(Saved(place, if (sign == Sign.Index) HUNDRED_MINUTES else 0, ended = false), saves.last(), case)
            assertTrue(saves.none { it.ended }, case)
            assertEquals(emptyList(), corrections.snapshot(), case)
        }
    }

    @Test fun aDisprovedLengthStaysUnknownAfterAJumpBack() = watching(direct) { saves ->
        direct.playsAt(FORTY_MINUTES, Sign.Buffer) { observePlaybackFor(direct, it) }
        direct.playsAt(TEN_MINUTES, Sign.Clock) { observePlaybackFor(direct, it) }
        progressJob?.join()
        saveProgress(false)?.join()
        assertEquals(Saved(TEN_MINUTES, 0, ended = false), saves.last())
    }

    @Test fun aFilmFinishedByAWrongLengthIsUnfinishedAgainWhenItGoesOn() {
        for (sign in listOf(Sign.Buffer, Sign.Clock)) for (watchedBefore in listOf(false, true)) {
            val input = PlaybackInput("film", "https://media.example/film.mkv", profileId = "1")
            val card = if (watchedBefore) film.copy(badges = listOf(WATCHED_BADGE)) else film
            watching(input, card) { saves ->
                input.playsAt(FORTY_MINUTES * 95 / 100, Sign.Clock) { observePlaybackFor(input, it) }
                progressJob?.join()
                assertEquals(Saved(FORTY_MINUTES, FORTY_MINUTES, ended = true), saves.last(), "$sign")
                assertEquals(true, state.value.detail?.item?.isWatched(), "$sign")
                input.playsAt(FORTY_MINUTES + 50_000, sign) { observePlaybackFor(input, it) }
                repeat(2) { again ->
                    observePlaybackFor(input, input.mediaProgress(FORTY_MINUTES + 51_000 + again * 1_000, FORTY_MINUTES))
                    saveProgress(false)?.join()
                }
                assertEquals(Saved(FORTY_MINUTES + 52_000, 0, ended = false), saves.last(), "$sign")
                assertEquals(if (watchedBefore) emptyList() else listOf("unwatched"), corrections.snapshot(), "$sign, watched before: $watchedBefore")
                assertEquals(watchedBefore, state.value.detail?.item?.isWatched(), "$sign")
            }
        }
    }

    @Test fun aHeaderASecondOrTwoShortStaysAFinishedFilm() = watching(direct) { saves ->
        val end = FORTY_MINUTES + 2_000
        observePlaybackFor(direct, PlayerFact.Buffered(listOf(BufferedRange(0, end))))
        for (position in end - 5_000..end step 500) observePlaybackFor(direct, direct.mediaProgress(position, FORTY_MINUTES))
        assertTrue(leavingInEndCredits())
        observePlaybackFor(direct, PlayerFact.Status("Ended"))
        progressJob?.join()
        assertEquals(Saved(FORTY_MINUTES, FORTY_MINUTES, ended = true), saves.last())
        assertEquals(emptyList(), corrections.snapshot())
    }

    private val corrections = EngineRequests<String>()

    private fun watching(input: PlaybackInput, card: Card = film, test: suspend ApplicationController.(EngineRequests<Saved>) -> Unit) = runBlocking {
        val saves = EngineRequests<Saved>()
        corrections.clear()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/api/profiles/1/progress") {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val record = body.getValue("record").jsonObject
                saves += Saved(record.getValue("position_millis").jsonPrimitive.long, record.getValue("duration_millis").jsonPrimitive.long,
                    body.getValue("ended").jsonPrimitive.boolean)
            }
            if (request.url.encodedPath == "/api/profiles/1/progress/correct")
                corrections += Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("action").jsonPrimitive.content
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", client = client, browserMode = false)
        try {
            ApplicationController(this).apply {
                connection = remote
                mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "1", playback = input, sourceTitle = card,
                    detail = DetailSnapshot(card, episodes = emptyList()))
                test(saves)
            }
            assertTrue(saves.isNotEmpty())
        } finally { remote.close() }
    }

    private companion object {
        const val AHEAD = 60_000L
        const val TEN_MINUTES = 600_000L
        const val FORTY_MINUTES = 2_400_000L
        const val FIFTY_MINUTES = 3_000_000L
        const val HUNDRED_MINUTES = 6_000_000L
    }
}
