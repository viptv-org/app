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
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.configureTransport
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertNotNull

internal class CorrectionStore(vararg places: Pair<Int, Long>) : AutoCloseable {
    private class Vault : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    private val directory = Files.createTempDirectory("viptv-local-correction-")
    private val secrets = Vault()
    private val path = storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets)
    lateinit var series: Card private set

    init {
        val native = connection()
        try { runBlocking { native.watch(places.toList()) } } finally { native.close() }
    }

    fun connection() = NativeLocalConnection(path, secrets, HttpClient(MockEngine {
        respond("""{"meta":{"id":"show","type":"series","name":"$SHOW","videos":[
            {"id":"show:1:1","title":"First Light","season":1,"episode":1,"released":"2020-01-06T00:00:00.000Z"},
            {"id":"show:1:2","title":"The Long Way Round","season":1,"episode":2,"released":"2020-01-13T00:00:00.000Z"},
            {"id":"show:1:3","title":"Low Tide","season":1,"episode":3,"released":"2020-01-20T00:00:00.000Z"}]}}""",
            headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() })

    private suspend fun NativeLocalConnection.watch(places: List<Pair<Int, Long>>) {
        val provider = Json.parseToJsonElement(engine.installAddon(PROFILE, "https://shows.example/manifest.json",
            """{"id":"shows.example","name":"Shows","version":"1","resources":["meta"],"types":["series"]}""")).jsonObject.getValue("id").jsonPrimitive.content
        val plan = Json.parseToJsonElement(engine.planDetail(PROFILE, "series", "tt1234567", provider)).jsonObject.getValue("operation").jsonPrimitive.content
        val item = json.decodeFromString<DetailSnapshot>(engine.projectDetail(plan,
            """{"meta":{"id":"tt1234567","type":"series","name":"$SHOW"}}""", 0u)).item
        series = item.copy(identity = MediaIdentity("show", "series", emptyList()))
        val opened = detail(PROFILE, series, 0)
        val input = PlaybackInput("fixture", "https://media.example/fixture", profileId = PROFILE,
            revision = assertNotNull(profileConfiguration(PROFILE)).scope.revision)
        for ((number, position) in places) recordProgress(input, opened.episodes[number - 1].copy(title = opened.item.title), position, LENGTH)
    }

    override fun close() { directory.toFile().deleteRecursively() }

    companion object {
        const val PROFILE = "default"
        const val SHOW = "Paper Lanterns"
        const val LENGTH = 1_000_000L
    }
}
