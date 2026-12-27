package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.FailureKind
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.correctHistory
import org.viptv.app.state.disconnect
import org.viptv.app.state.isFinished
import org.viptv.app.state.navigate
import org.viptv.app.state.removeFromContinueWatching
import org.viptv.app.state.retryMutation
import org.viptv.app.state.toggleWatched
import org.viptv.app.state.watchedTarget
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalCorrectionTest {
    private class Vault : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Device : AutoCloseable {
        val clock = ControllerClock()
        var broken = false
        var addons: CompletableDeferred<Unit>? = null
        private val directory = Files.createTempDirectory("viptv-local-correction-")
        private val secrets = Vault()
        private val path = storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets)
        private var native = connection()
        lateinit var controller: ApplicationController private set
        lateinit var episodes: List<Card> private set

        val state get() = controller.state.value
        val continuing get() = assertNotNull(state.home).rows.find { it.id == CONTINUE_ROW }?.cards.orEmpty()

        private fun connection() = NativeLocalConnection(path, secrets, HttpClient(MockEngine {
            respond("""{"meta":{"id":"show","type":"series","name":"Paper Lanterns","videos":[
                {"id":"show:1:1","title":"First Light","season":1,"episode":1,"released":"2020-01-06T00:00:00.000Z"},
                {"id":"show:1:2","title":"The Long Way Round","season":1,"episode":2,"released":"2020-01-13T00:00:00.000Z"},
                {"id":"show:1:3","title":"Low Tide","season":1,"episode":3,"released":"2020-01-20T00:00:00.000Z"}]}}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() })

        fun watch(vararg places: Pair<Int, Long>) = runBlocking {
            val opened = native.detail(PROFILE, installed(), 0)
            episodes = opened.episodes
            val input = PlaybackInput("fixture", "https://media.example/fixture", profileId = PROFILE,
                revision = assertNotNull(native.profileConfiguration(PROFILE)).scope.revision)
            for ((number, position) in places) native.recordProgress(input, episodes[number - 1].copy(title = opened.item.title), position, LENGTH)
        }

        private fun installed(): Card {
            val provider = Json.parseToJsonElement(native.engine.installAddon(PROFILE, "https://shows.example/manifest.json",
                """{"id":"shows.example","name":"Shows","version":"1","resources":["meta"],"types":["series"]}""")).jsonObject.getValue("id").jsonPrimitive.content
            val plan = Json.parseToJsonElement(native.engine.planDetail(PROFILE, "series", "tt1234567", provider)).jsonObject.getValue("operation").jsonPrimitive.content
            val item = native.json.decodeFromString<DetailSnapshot>(native.engine.projectDetail(plan,
                """{"meta":{"id":"tt1234567","type":"series","name":"Paper Lanterns"}}""", 0u)).item
            return item.copy(identity = MediaIdentity("show", "series", emptyList()))
        }

        fun start() {
            val waiting = clock.waitingFor(native)
            val device = object : LocalConnection by waiting {
                override suspend fun refreshHome(profile: String) = run { addons?.await(); waiting.refreshHome(profile) }
                override suspend fun correctProgress(profile: String, display: HistoryDisplay, correction: HistoryCorrection) =
                    run { check(!broken) { "the store is closed" }; waiting.correctProgress(profile, display, correction) }
                override fun close() = Unit
            }
            controller = ApplicationController(clock.scope, NoSession)
            controller.local = device
            controller.accept(clock.act { device.bootstrap(PROFILE) })
            clock.settle()
        }

        fun restart() {
            controller.disconnect()
            clock.settle()
            native.close()
            native = connection()
            start()
        }

        fun open(screen: Screen) { controller.navigate(screen); clock.settle() }

        fun history(): List<HistoryDisplay> { open(Screen.Home); open(Screen.History); return state.history }

        override fun close() {
            addons?.complete(Unit)
            controller.disconnect()
            clock.close()
            native.close()
            directory.toFile().deleteRecursively()
        }
    }

    private fun onDevice(vararg places: Pair<Int, Long>, test: Device.() -> Unit) = Device().use { device ->
        device.watch(*places)
        device.start()
        device.test()
    }

    private fun Device.stands(what: String, vararg expected: Pair<String, Double?>) {
        for (moment in listOf("at once", "after a restart")) {
            assertEquals(expected.toList(), continuing.map { it.identity.id to it.progress }, "$what, $moment")
            if (moment == "at once") restart()
        }
    }

    @Test fun anEpisodeMarkedWatchedHandsOverToTheNextOneAndUnwatchedBringsItBack() = onDevice(1 to 400_000L) {
        val first = continuing.single()
        controller.toggleWatched(first)
        assertTrue(continuing.single().isFinished(), "the card waits for the store")
        clock.settle()
        stands("marked watched", "show:1:2" to null)

        val next = continuing.single()
        controller.toggleWatched(next)
        clock.settle()
        stands("the next one marked without having been played", "show:1:3" to null)

        val rows = history()
        assertEquals(listOf("show:1:2", "show:1:1"), rows.map { it.entry.card.identity.id })
        assertTrue(rows.all { it.watched })
        controller.correctHistory(rows.first(), HistoryCorrection.Unwatched)
        assertFalse(state.history.first().watched, "the row waits for the store")
        clock.settle()
        stands("marked unwatched", "show:1:2" to 0.0)
        assertEquals(listOf(false to 0.0, true to 1_000.0), history().map { it.watched to it.position })
    }

    @Test fun aPlaceSetInHistoryIsWhereItResumesAndNinetyPercentFinishesIt() = onDevice(1 to 400_000L) {
        controller.correctHistory(history().single(), HistoryCorrection.Position(600))
        assertEquals(600.0, state.history.single().position)
        clock.settle()
        stands("set to 600 seconds", "show:1:1" to 0.6)

        controller.correctHistory(history().single(), HistoryCorrection.Position(900))
        assertTrue(state.history.single().watched)
        clock.settle()
        stands("set to 90 %", "show:1:2" to null)
        assertTrue(history().single().watched)
    }

    @Test fun aChangeTheStoreRefusesPutsEverythingBackAndRetrySavesIt() = onDevice(1 to 400_000L) {
        val row = history().single()
        val target = watchedTarget(row.entry.card)
        broken = true
        for ((correction, reason) in listOf(
            HistoryCorrection.Watched to "Could not mark this title watched. Try again.",
            HistoryCorrection.Unwatched to "Could not mark this title unwatched. Try again.",
            HistoryCorrection.Position(600) to "Could not set where this title resumes. Try again.",
        )) {
            val before = state.history to continuing
            controller.correctHistory(row, correction)
            assertFalse(before == state.history to continuing, "$correction waits for the store")
            clock.settle()
            assertEquals(before, state.history to continuing, "$correction")
            assertEquals(reason, state.mutations.failure(target))
            assertEquals(FailureKind.NoAnswer, state.mutations.failed(target)?.kind)
        }
        broken = false
        controller.retryMutation(target)
        clock.settle()
        assertNull(state.mutations.failure(target))
        stands("retried", "show:1:1" to 0.6)
    }

    @Test fun aCorrectedRowKeepsItsPlaceUntilHistoryIsReadAgain() = onDevice(1 to 400_000L, 2 to 400_000L) {
        val rows = history().map { it.entry.card.identity.id }
        controller.correctHistory(state.history.last(), HistoryCorrection.Watched)
        clock.settle()
        assertEquals(rows, state.history.map { it.entry.card.identity.id })
        assertEquals(rows.reversed(), history().map { it.entry.card.identity.id })
    }

    @Test fun continueWatchingMovesOnBeforeASlowAddonAnswers() = onDevice(1 to 400_000L) {
        addons = CompletableDeferred()
        controller.toggleWatched(continuing.single())
        clock.settle()
        assertEquals(listOf("show:1:2"), continuing.map { it.identity.id })
    }

    @Test fun aTitleTakenOffContinueWatchingStaysOffWhenItIsMarked() = onDevice(1 to 400_000L) {
        controller.removeFromContinueWatching(continuing.single())
        clock.settle()
        for (correction in listOf(HistoryCorrection.Watched, HistoryCorrection.Unwatched, HistoryCorrection.Position(600))) {
            controller.correctHistory(history().single(), correction)
            clock.settle()
            stands("$correction")
        }
    }

    private companion object {
        const val PROFILE = "default"
        const val LENGTH = 1_000_000L
    }
}
