package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class LocalFinishedTitleTest {
    private class MemorySecrets : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    private val series = MediaIdentity("fixture-series", "series", emptyList())

    private fun episode(number: Long) = Card(
        identity = MediaIdentity("fixture-series:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:fixture",
        title = "Fixture Show",
        subtitle = "S1 E$number",
        badges = emptyList(),
        parent_identity = series,
    )

    @Test
    fun aShortOpenOfAFinishedLocalEpisodeStaysFinishedAndKeepsTheNextEpisodeInContinueWatching() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-local-finished-title-")
        val secrets = MemorySecrets()
        val local = NativeLocalConnection(
            storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets),
            secrets,
            HttpClient(MockEngine { error("Local progress must not request a provider") }) { configureTransport() },
        )
        try {
            val profile = "default"
            val first = episode(1)
            val second = episode(2)
            val input = PlaybackInput("fixture", "https://media.example/fixture", profileId = profile,
                revision = assertNotNull(local.profileConfiguration(profile)).scope.revision)
            local.recordProgress(input, first, 1_330_000, 1_420_000)
            local.recordProgress(input, second, 300_000, 1_420_000)

            val finished = assertNotNull(local.history(profile).find { it.entry.card.identity == first.identity })
            assertEquals("Watched", finished.entry.card.subtitle)
            val continueBefore = assertNotNull(assertNotNull(local.bootstrap(profile).home).rows.find { it.id == CONTINUE_ROW })
            assertEquals(listOf(second.identity), continueBefore.cards.map { it.identity })

            local.recordProgress(input, first, 3_000, 1_420_000)

            val after = assertNotNull(local.history(profile).find { it.entry.card.identity == first.identity })
            assertEquals(finished, after, "a short open changes nothing about the finished episode")
            val continueAfter = assertNotNull(assertNotNull(local.bootstrap(profile).home).rows.find { it.id == CONTINUE_ROW })
            assertEquals(listOf(second.identity), continueAfter.cards.map { it.identity },
                "Continue Watching still offers the next episode")
            assertEquals(continueBefore.cards.single().progress, continueAfter.cards.single().progress)
        } finally {
            local.close()
            directory.toFile().deleteRecursively()
        }
    }
}
