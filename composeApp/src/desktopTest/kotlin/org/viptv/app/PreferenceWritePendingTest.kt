package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import org.viptv.app.state.*
import kotlin.test.*

class PreferenceWritePendingTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val saved = ProfilePreferences(next_episode_button = false, skip_intros = false)

    private fun snapshot(preferences: ProfilePreferences, revision: Long = 4) =
        Json.encodeToString(PreferencesSnapshot(revision, preferences))

    private inner class Fixture(scope: CoroutineScope, scheduler: TestCoroutineScheduler, reply: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val writes = EngineRequests<ProfilePreferences>()
        val client = HttpClient(MockEngine) {
            engine { dispatcher = StandardTestDispatcher(scheduler); addHandler(reply) }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                preferences = PreferencesSnapshot(4, saved))
        }
        fun close() { controller.mutationJobs.values.toList().forEach { it.cancel() }; remote.close() }
    }

    @Test fun aToggledRowFlipsInTheFrameDropsTheRepeatAndKeepsTheHostsAnswer() = runTest {
        val release = CompletableDeferred<Unit>()
        val writes = EngineRequests<ProfilePreferences>()
        val f = Fixture(this, testScheduler) { request ->
            writes += Json.decodeFromString<ProfilePreferences>(
                Json.parseToJsonElement((request.body as io.ktor.http.content.TextContent).text).jsonObject.getValue("preferences").toString())
            release.await()
            respond(snapshot(saved.copy(next_episode_button = true), revision = 5), headers = json)
        }
        try {
            val target = preferenceTarget("Next episode button")
            f.controller.updatePreferences(saved.copy(next_episode_button = true), "Next episode button")
            runCurrent()
            assertTrue(f.controller.state.value.preferences?.preferences?.next_episode_button == true,
                "the row flips in the frame of the press")
            assertTrue(f.controller.state.value.mutations.isPending(target))

            f.controller.updatePreferences(saved.copy(next_episode_button = true), "Next episode button")
            runCurrent()
            assertEquals(1, writes.size, "a repeat press on the pending row is dropped")

            release.complete(Unit)
            advanceUntilIdle()
            assertTrue(f.controller.state.value.preferences?.preferences?.next_episode_button == true)
            assertEquals(5, f.controller.state.value.preferences?.revision)
            assertFalse(f.controller.state.value.mutations.isPending(target))
        } finally { release.complete(Unit); f.close() }
    }

    @Test fun aRefusedWritePutsTheLastGoodValueBackAndRetriesFromTheRow() = runTest {
        var puts = 0
        val f = Fixture(this, testScheduler) { _ ->
            puts++
            if (puts == 1) respond("nope", HttpStatusCode.InternalServerError)
            else respond(snapshot(saved.copy(skip_intros = true), revision = 5), headers = json)
        }
        try {
            val target = preferenceTarget("Skip intros")
            f.controller.updatePreferences(saved.copy(skip_intros = true), "Skip intros")
            advanceUntilIdle()
            assertFalse(f.controller.state.value.preferences?.preferences?.skip_intros == true, "the refused value is reverted")
            assertEquals(4, f.controller.state.value.preferences?.revision)
            assertNull(f.controller.state.value.preferencesError, "the row says why, not the page")
            assertNotNull(f.controller.state.value.mutations.failure(target))

            f.controller.retryMutation(target)
            advanceUntilIdle()
            assertEquals(2, puts)
            assertTrue(f.controller.state.value.preferences?.preferences?.skip_intros == true)
            assertNull(f.controller.state.value.mutations.failure(target))
        } finally { f.close() }
    }

    @Test fun rapidChangesOnDifferentControlsChainTheLatestRevision() = runTest {
        val release = CompletableDeferred<Unit>()
        val writes = EngineRequests<Pair<Long, ProfilePreferences>>()
        var revision = 4L
        val f = Fixture(this, testScheduler) { request ->
            val body = Json.parseToJsonElement((request.body as io.ktor.http.content.TextContent).text).jsonObject
            val sent = body.getValue("revision").jsonPrimitive.long
            val preferences = Json.decodeFromString<ProfilePreferences>(body.getValue("preferences").toString())
            writes += sent to preferences
            if (writes.size == 1) release.await()
            if (sent != revision) respond("{\"error\":\"revision_conflict\"}", HttpStatusCode.Conflict, headers = json)
            else {
                revision += 1
                respond(snapshot(preferences, revision), headers = json)
            }
        }
        try {
            f.controller.updatePreferences(saved.copy(next_episode_button = true), nextEpisodeButtonRow)
            runCurrent()
            assertEquals(1, writes.size)
            assertTrue(f.controller.state.value.preferences?.preferences?.next_episode_button == true, "the first control flips at once")
            f.controller.updatePreferences(saved.copy(next_episode_button = true, skip_intros = true), skipIntrosRow)
            f.controller.updatePreferences(saved.copy(next_episode_button = true, skip_intros = true, remembered_source_reuse = false), rememberedSourceRow)
            runCurrent()
            assertEquals(1, writes.size, "the follow-up controls wait for the first write")
            release.complete(Unit)
            advanceUntilIdle()
            val state = f.controller.state.value
            assertNull(state.preferencesError)
            assertTrue(state.mutations.entries.isEmpty(), "all writes settled: ${state.mutations.entries}")
            assertEquals(true, state.preferences?.preferences?.next_episode_button)
            assertEquals(true, state.preferences?.preferences?.skip_intros)
            assertEquals(false, state.preferences?.preferences?.remembered_source_reuse)
            assertEquals(listOf(4L, 5L), writes.map { it.first }, "every write uses the latest server revision")
            assertEquals(2, writes.size, "changes queued behind an in-flight write coalesce")
            assertEquals(6L, state.preferences?.revision)
        } finally { release.complete(Unit); f.close() }
    }

    @Test fun aFailedFollowUpRevertsOnlyItsChangeAndRetriesFromTheLatestRevision() = runTest {
        val writes = EngineRequests<Pair<Long, ProfilePreferences>>()
        var revision = 4L
        var failWrite = 0
        val f = Fixture(this, testScheduler) { request ->
            val body = Json.parseToJsonElement((request.body as io.ktor.http.content.TextContent).text).jsonObject
            val sent = body.getValue("revision").jsonPrimitive.long
            val preferences = Json.decodeFromString<ProfilePreferences>(body.getValue("preferences").toString())
            writes += sent to preferences
            if (sent != revision) respond("{\"error\":\"revision_conflict\"}", HttpStatusCode.Conflict, headers = json)
            else if (writes.size == failWrite) respond("nope", HttpStatusCode.InternalServerError)
            else {
                revision += 1
                respond(snapshot(preferences, revision), headers = json)
            }
        }
        try {
            f.controller.updatePreferences(saved.copy(next_episode_button = true), nextEpisodeButtonRow)
            advanceUntilIdle()
            assertEquals(5L, f.controller.state.value.preferences?.revision)
            failWrite = 2
            f.controller.updatePreferences(saved.copy(next_episode_button = true, skip_intros = true), skipIntrosRow)
            advanceUntilIdle()
            val failed = f.controller.state.value
            assertEquals(5L, failed.preferences?.revision, "the refused change goes back to the last good snapshot")
            assertEquals(true, failed.preferences?.preferences?.next_episode_button, "the earlier accepted change stays")
            assertEquals(false, failed.preferences?.preferences?.skip_intros, "the refused change is reverted")
            assertNull(failed.preferencesError)
            assertNotNull(failed.mutations.failure(preferenceTarget(skipIntrosRow)))
            f.controller.retryMutation(preferenceTarget(skipIntrosRow))
            advanceUntilIdle()
            val savedState = f.controller.state.value
            assertEquals(6L, savedState.preferences?.revision)
            assertEquals(true, savedState.preferences?.preferences?.next_episode_button)
            assertEquals(true, savedState.preferences?.preferences?.skip_intros)
            assertNull(savedState.preferencesError)
            assertNull(savedState.mutations.failure(preferenceTarget(skipIntrosRow)))
            assertEquals(listOf(4L, 5L, 5L), writes.map { it.first }, "the retry sends the revision the server returned")
        } finally { f.close() }
    }

    @Test fun aRejectedChoiceNeverFlipsTheRowAndShowsWhy() = runTest {
        var puts = 0
        val f = Fixture(this, testScheduler) { _ -> puts++; respond(snapshot(saved), headers = json) }
        try {
            val target = preferenceTarget("Household PIN")
            f.controller.mutable.value = f.controller.state.value.copy(parentSettings = null)
            f.controller.changeParentPin("", "1234")
            advanceUntilIdle()
            assertEquals(0, puts, "a rejected press sends nothing")
            assertEquals("Refresh parental controls first.", f.controller.state.value.mutations.failure(target))
        } finally { f.close() }
    }

    @Test fun steppingThroughASubtitleSettingKeepsTheLastStep() = runTest {
        val styled = saved.copy(subtitle_edge_style = "auto", subtitle_lift = 0)
        for (inPlayer in listOf(false, true)) {
            val release = CompletableDeferred<Unit>()
            val writes = EngineRequests<ProfilePreferences>()
            val f = Fixture(this, testScheduler) { request ->
                val sent = Json.decodeFromString<ProfilePreferences>(
                    Json.parseToJsonElement((request.body as io.ktor.http.content.TextContent).text).jsonObject.getValue("preferences").toString())
                writes += sent
                if (writes.size == 1) release.await()
                respond(snapshot(sent, 4L + writes.size), headers = json)
            }
            f.controller.mutable.value = f.controller.state.value.copy(preferences = PreferencesSnapshot(4, styled))
            fun shown() = f.controller.state.value.preferences!!.preferences
            fun choose(next: ProfilePreferences) {
                if (inPlayer) f.controller.savePlaybackPreferences(next) else f.controller.updatePreferences(next, "Position")
                runCurrent()
            }
            val target = preferenceTarget(if (inPlayer) PLAYER_SETTINGS_TARGET else "Position")
            try {
                for (lift in listOf(20, 10, 0)) {
                    choose(shown().copy(subtitle_lift = lift))
                    assertEquals(lift, shown().subtitle_lift, "$lift shows in the frame of its press")
                }
                choose(shown().copy(subtitle_edge_style = "shadow"))
                assertEquals(1, writes.size)
                release.complete(Unit); advanceUntilIdle()
                assertEquals(listOf(20 to "auto", 0 to "shadow"), writes.map { it.subtitle_lift to it.subtitle_edge_style })
                assertEquals(0 to "shadow", shown().let { it.subtitle_lift to it.subtitle_edge_style })
                assertFalse(f.controller.state.value.mutations.isPending(target))
            } finally { release.complete(Unit); f.close() }
        }
    }

    @Test fun aRefusedSubtitleSettingReturnsToTheSavedOneUnlessALaterPressIsOut() = runTest {
        val styled = saved.copy(subtitle_edge_style = "auto", subtitle_lift = 0)
        val release = CompletableDeferred<Unit>()
        var puts = 0
        val f = Fixture(this, testScheduler) { request ->
            if (++puts == 1) { release.await(); respond("nope", HttpStatusCode.InternalServerError) }
            else if (puts == 2) respond(snapshot(Json.decodeFromString<ProfilePreferences>(Json.parseToJsonElement(
                (request.body as io.ktor.http.content.TextContent).text).jsonObject.getValue("preferences").toString()), 5), headers = json)
            else respond("nope", HttpStatusCode.InternalServerError)
        }
        f.controller.mutable.value = f.controller.state.value.copy(preferences = PreferencesSnapshot(4, styled))
        fun lift() = f.controller.state.value.preferences!!.preferences.subtitle_lift
        try {
            f.controller.savePlaybackPreferences(styled.copy(subtitle_lift = 20)); runCurrent()
            f.controller.savePlaybackPreferences(styled.copy(subtitle_lift = 10)); runCurrent()
            release.complete(Unit); advanceUntilIdle()
            assertEquals(10, lift(), "The later press is saved")
            assertNull(f.controller.state.value.mutations.failure(preferenceTarget(PLAYER_SETTINGS_TARGET)))
            f.controller.savePlaybackPreferences(styled.copy(subtitle_lift = 20)); runCurrent()
            advanceUntilIdle()
            assertEquals(10, lift(), "A refused value goes back to the last good one")
            assertNotNull(f.controller.state.value.mutations.failure(preferenceTarget(PLAYER_SETTINGS_TARGET)))
        } finally { release.complete(Unit); f.close() }
    }
}
