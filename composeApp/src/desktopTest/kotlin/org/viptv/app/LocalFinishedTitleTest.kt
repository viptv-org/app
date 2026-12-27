package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.history.watchState
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.isResuming
import org.viptv.app.state.resumableFraction
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    private fun film(number: Int) = Card(identity = MediaIdentity("fixture-film-$number", "movie", emptyList()), provider_id = "addon:fixture",
        title = "Fixture Film $number", badges = emptyList())

    private fun onDevice(test: suspend NativeLocalConnection.(PlaybackInput) -> Unit) = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-local-finished-title-")
        val secrets = MemorySecrets()
        val local = NativeLocalConnection(
            storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets),
            secrets,
            HttpClient(MockEngine { error("Local progress must not request a provider") }) { configureTransport() },
        )
        try {
            local.test(PlaybackInput("fixture", "https://media.example/fixture", profileId = PROFILE,
                revision = assertNotNull(local.profileConfiguration(PROFILE)).scope.revision))
        } finally {
            local.close()
            directory.toFile().deleteRecursively()
        }
    }

    private fun HomeSnapshot?.continuing(): List<Card> = assertNotNull(this).rows.find { it.id == CONTINUE_ROW }?.cards.orEmpty()

    @Test
    fun aShortOpenOfAFinishedLocalEpisodeStaysFinishedAndKeepsTheNextEpisodeInContinueWatching() = onDevice { input ->
        val first = episode(1)
        val second = episode(2)
        recordProgress(input, first, 1_330_000, 1_420_000)
        recordProgress(input, second, 300_000, 1_420_000)

        val finished = assertNotNull(history(PROFILE).find { it.entry.card.identity == first.identity })
        assertEquals("Watched", finished.entry.card.subtitle)
        val continueBefore = bootstrap(PROFILE).home.continuing()
        assertEquals(listOf(second.identity), continueBefore.map { it.identity })

        recordProgress(input, first, 3_000, 1_420_000)

        val after = assertNotNull(history(PROFILE).find { it.entry.card.identity == first.identity })
        assertEquals(finished, after, "a short open changes nothing about the finished episode")
        val continueAfter = bootstrap(PROFILE).home.continuing()
        assertEquals(listOf(second.identity), continueAfter.map { it.identity }, "Continue Watching still offers the next episode")
        assertEquals(continueBefore.single().progress, continueAfter.single().progress)
    }

    @Test
    fun aLocalPlaceWithoutALengthIsOfferedToResumeWithoutABarOrATime() = onDevice { input ->
        recordProgress(input, episode(3), 300_000, null)
        for ((read, home) in listOf("the start" to bootstrap(PROFILE).home, "a refresh" to refreshHome(PROFILE))) {
            val card = home.continuing().single()
            assertEquals(episode(3).identity, card.identity, read)
            assertTrue(card.isResuming(), read)
            assertNull(card.resumableFraction(), read)
            assertEquals("S1 E3", card.subtitle, read)
        }
    }

    @Test
    fun localHistorySaysWhetherATitleIsInProgressWithAndWithoutALength() = onDevice { input ->
        for ((position, duration, state) in listOf(
            Triple(300_000L, null, "In progress"),
            Triple(600_000L, 1_420_000L, "In progress"),
            Triple(1_330_000L, 1_420_000L, "Watched"),
            Triple(600_000L, 1_420_000L, "Watched · Rewatch in progress"),
        )) {
            recordProgress(input, episode(3), position, duration)
            assertEquals(state, history(PROFILE).single().watchState(), "$position of $duration")
        }
    }

    @Test
    fun continueWatchingPagesOnWhereTheRowOnHomeEnds() = onDevice { input ->
        for (number in 1..30) recordProgress(input, film(number), 300_000, 1_420_000)
        val first = assertNotNull(continuation(PROFILE))
        val second = assertNotNull(continuation(PROFILE, offset = 24))
        assertEquals(listOf("24", null), listOf(first, second).map { it.next_cursor })
        val listed = (first.entries + second.entries).map { it.card.identity }
        assertEquals((1..30).map { film(it).identity }.toSet(), listed.toSet())
        assertEquals(30, listed.size)
        assertEquals(listed.take(12), refreshHome(PROFILE).continuing().map { it.identity })
    }

    @Test
    fun aTitleTakenOffContinueWatchingStaysInHistoryAndComesBackAsItWas() = onDevice { input ->
        recordProgress(input, episode(2), 300_000, 1_420_000)
        val card = refreshHome(PROFILE).continuing().single()
        val watched = history(PROFILE)

        removeFromContinueWatching(PROFILE, card)
        for ((read, home) in listOf("the start" to bootstrap(PROFILE).home, "a refresh" to refreshHome(PROFILE)))
            assertEquals(emptyList(), home.continuing(), read)
        assertEquals(emptyList(), assertNotNull(continuation(PROFILE)).entries)
        assertEquals(watched, history(PROFILE))

        returnToContinueWatching(PROFILE, card)
        assertEquals(listOf(card), refreshHome(PROFILE).continuing())
        assertEquals(watched, history(PROFILE))
    }

    private companion object { const val PROFILE = "default" }
}
