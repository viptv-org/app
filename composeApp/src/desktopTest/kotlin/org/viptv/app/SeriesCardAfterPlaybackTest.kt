package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.components.NextEpisodes
import org.viptv.app.components.caughtUpNextCaption
import org.viptv.app.components.episodeCaption
import org.viptv.app.components.isCaughtUp
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.ContinueWatchingList
import org.viptv.app.state.ContinueWatchingRead
import org.viptv.app.state.continueWatching
import org.viptv.app.state.isResuming
import org.viptv.app.state.withReflectedProgress
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class SeriesCardAfterPlaybackTest {
    private class MemorySecrets : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    private data class Shown(val id: String, val title: String, val subtitle: String?, val progress: Double?)

    private fun Card.shown() = Shown(identity.id, title, subtitle, progress)

    private fun HomeSnapshot?.continuing(): List<Card> = assertNotNull(this).rows.find { it.id == CONTINUE_ROW }?.cards.orEmpty()

    private fun showing(detail: DetailSnapshot, continuing: List<Card>) = ApplicationState(selectedProfile = PROFILE, detail = detail,
        home = HomeSnapshot(Scope("local", "local", PROFILE, 1), 1, rows = listOf(HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE),
            id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = continuing)), complete = true),
        continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList(PROFILE, continuing, next = null)))

    private fun ApplicationState.cards() = listOf(home.continuing(), assertNotNull(continueWatching).cards).map { list -> list.map { it.shown() } }

    private val show = Card(MediaIdentity("tt0000042", "series", emptyList()), provider_id = "addon:4", title = SHOW, badges = emptyList())

    private fun episode(number: Long, title: String) = show.copy(title = title, parent_identity = show.identity,
        identity = MediaIdentity("tt0000042:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)))

    @Test fun theNextEpisodeStandsUnderTheShowsNameWithItsOwn() {
        val first = episode(1, "First Light")
        for ((name, line) in listOf("The Long Way Round" to "S1 E2 · The Long Way Round", SHOW to "S1 E2", "" to "S1 E2", "tt0000042:1:2" to "S1 E2")) {
            val second = episode(2, name)
            val before = first.copy(title = SHOW, subtitle = "S1 E1 · First Light", progress = 0.8)
            val after = showing(DetailSnapshot(show, episodes = listOf(first, second)), listOf(before)).withReflectedProgress(first, null, finished = true)
            val expected = listOf(Shown(second.identity.id, SHOW, line, null))
            assertEquals(listOf(expected, expected), after.cards(), "an episode named \"$name\"")
        }
    }

    @Test fun anEpisodeWithoutASeasonIsNamedLikeTheEnginesCard() {
        val seasonless = episode(7, "Low Tide").let { it.copy(identity = it.identity.copy(episode = EpisodeCoordinates("absolute", null, 7))) }
        assertEquals("E7 · Low Tide", seasonless.episodeCaption(SHOW))
        assertEquals("E7", seasonless.copy(title = SHOW).episodeCaption(SHOW))
    }

    @Test fun theLastEpisodeLosesItsSecondLineOnceItIsFinished() {
        val last = episode(1, "First Light")
        val before = last.copy(title = SHOW, subtitle = "S1 E1 · First Light", progress = 0.8)
        val after = showing(DetailSnapshot(show, episodes = listOf(last)), listOf(before)).withReflectedProgress(last, null, finished = true)
        val expected = listOf(Shown(last.identity.id, SHOW, null, null))
        assertEquals(listOf(expected, expected), after.cards())
    }

    @Test fun aHalfWatchedSeriesHasTheSameCardStraightAfterPlaybackAndAfterARestart() {
        for (id in listOf("private-show", "tt0000042")) onDevice(id) { path, secrets ->
            val local = connection(path, secrets, id)
            val (straight, refreshed) = try {
                val opened = local.detail(PROFILE, local.installed(id), 0)
                val second = opened.episodes[1]
                val input = PlaybackInput("fixture", "https://media.example/fixture", profileId = PROFILE,
                    revision = assertNotNull(local.profileConfiguration(PROFILE)).scope.revision)
                local.recordProgress(input, second.copy(title = opened.item.title), 400_000, 1_000_000)
                showing(opened, emptyList()).withReflectedProgress(second, 0.4, rewatched = true).home.continuing() to
                    local.refreshHome(PROFILE).continuing()
            } finally { local.close() }
            val reopened = connection(path, secrets, id)
            val restarted = try { reopened.bootstrap(PROFILE).home.continuing() } finally { reopened.close() }

            val expected = listOf(Shown("$id:1:2", SHOW, "S1 E2 · The Long Way Round", 0.4))
            for ((moment, cards) in listOf("straight after playback" to straight, "after a refresh" to refreshed, "after a restart" to restarted))
                assertEquals(expected, cards.map { it.shown() }, "$id, $moment")
        }
    }

    @Test fun aFinishedEpisodeHandsItsPlaceToTheNextOneOnTheDevice() {
        for ((dates, expected) in listOf(
            listOf("2020-01-06T00:00:00.000Z", "2020-01-13T00:00:00.000Z") to Shown("show:1:2", SHOW, "S1 E2 · The Long Way Round", null),
            listOf("2020-01-06T00:00:00.000Z", "2100-01-13T00:00:00.000Z") to Shown("show:1:1", SHOW, null, null),
        )) onDevice("finished") { path, secrets ->
            val waiting = expected.id == "show:1:1"
            val local = connection(path, secrets, "show", dates)
            val refreshed = try {
                val opened = local.detail(PROFILE, local.installed("show"), 0)
                val input = PlaybackInput("fixture", "https://media.example/fixture", profileId = PROFILE,
                    revision = assertNotNull(local.profileConfiguration(PROFILE)).scope.revision)
                local.recordProgress(input, opened.episodes.first().copy(title = opened.item.title), 1_000_000, 1_000_000)
                local.refreshHome(PROFILE).continuing() to assertNotNull(local.continuation(PROFILE))
            } finally { local.close() }
            val reopened = connection(path, secrets, "show", dates)
            val restarted = try { reopened.bootstrap(PROFILE).let { it.home.continuing() to assertNotNull(it.continuation) } } finally { reopened.close() }

            for ((moment, read) in listOf("after a refresh" to refreshed, "after a restart" to restarted)) {
                val card = read.first.single()
                assertEquals(expected, card.shown(), moment)
                assertEquals(waiting, card.isCaughtUp(), moment)
                assertFalse(card.isResuming(), "$moment, an episode nobody started isn't half watched")
                val waitedFor = NextEpisodes.Empty.announced(read.second.entries)[card]
                assertEquals("S1 E2 · Jan 13".takeIf { waiting }, waitedFor?.caughtUpNextCaption(), moment)
            }
        }
    }

    private fun onDevice(name: String, test: suspend (String, SecretStore) -> Unit) = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-series-card-$name-")
        val secrets = MemorySecrets()
        try { test(storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets), secrets) }
        finally { directory.toFile().deleteRecursively() }
    }

    private fun connection(path: String, secrets: SecretStore, id: String, dates: List<String> = listOf("", "")) = NativeLocalConnection(path, secrets, HttpClient(MockEngine {
        respond("""{"meta":{"id":"$id","type":"series","name":"$SHOW","videos":[
            {"id":"$id:1:1","title":"First Light","season":1,"episode":1,"released":"${dates[0]}"},
            {"id":"$id:1:2","title":"The Long Way Round","season":1,"episode":2,"released":"${dates[1]}"}]}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() })

    private fun NativeLocalConnection.installed(id: String): Card {
        val provider = Json.parseToJsonElement(engine.installAddon(PROFILE, "https://shows.example/manifest.json",
            """{"id":"shows.example","name":"Shows","version":"1","resources":["meta"],"types":["series"]}""")).jsonObject.getValue("id").jsonPrimitive.content
        val plan = Json.parseToJsonElement(engine.planDetail(PROFILE, "series", "tt1234567", provider)).jsonObject.getValue("operation").jsonPrimitive.content
        val item = json.decodeFromString<DetailSnapshot>(engine.projectDetail(plan, """{"meta":{"id":"tt1234567","type":"series","name":"$SHOW"}}""", 0u)).item
        return item.copy(identity = MediaIdentity(id, "series", emptyList()))
    }

    private companion object {
        const val PROFILE = "default"
        const val SHOW = "Paper Lanterns"
    }
}
