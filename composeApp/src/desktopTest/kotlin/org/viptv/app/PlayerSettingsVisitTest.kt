package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import org.viptv.app.features.settings.rememberedSourceRow

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSettingsVisitTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val source = SourceCandidate("opaque-stream", "addon:1", "Fixture")
    private val other = SourceCandidate("other-stream", "addon:2", "Other fixture")

    private class Server {
        val opens = mutableListOf<JsonObject>()
        val heartbeats = mutableListOf<String>()
        val released = mutableListOf<String>()
        var heartbeat: (String) -> HttpStatusCode = { HttpStatusCode.OK }
        var preferences = PreferencesSnapshot(revision = 3)
        var gateway = false
        var rejectPreferences = false
        var offsetSeconds = 0.0
        var subtitleIndex: Int? = null
        var refused = false
        var held: CompletableDeferred<Unit>? = null
    }

    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun TestScope.controller(server: Server): ApplicationController {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            server.opens += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            val n = server.opens.size
                            val asked = server.opens.last()["position"]?.jsonPrimitive?.doubleOrNull
                            val subtitle = server.subtitleIndex?.let { """,
                                "selected_subtitle":{"input_index":$it,"output_index":0,"output_stream_index":0,"language":"eng"},
                                "subtitle_tracks":[{"input_index":$it,"selected":true,"supported":true}]""" }.orEmpty()
                            server.held?.await()
                            if (server.refused) json("""{"error":"The gateway could not be reached."}""", HttpStatusCode.BadGateway)
                            else if (server.gateway) json("""{"id":"lease-$n","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"gateway","format":"hls","url":"https://watch.example/gateway/$n/index.m3u8","position":0,
                                "mode":"remux","audio_mode":"copy","timeline_offset_seconds":${asked?.takeIf { it > 0 } ?: server.offsetSeconds},
                                "selected_audio":{"input_index":3,"output_audio_ordinal":0,"language":"jpn"},
                                "audio_tracks":[{"input_index":3,"selected":true}]$subtitle}}""")
                            else json("""{"id":"lease-$n","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/movie-$n.mp4","position":${server.opens.last()["position"]}}}""")
                        }
                        path.endsWith("/heartbeat") -> {
                            val lease = path.removePrefix("/api/playback/").removeSuffix("/heartbeat")
                            server.heartbeats += lease
                            val status = server.heartbeat(lease)
                            json(if (status == HttpStatusCode.OK) "{}" else """{"error":"playback_expired"}""", status)
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                            server.released += path.removePrefix("/api/playback/"); json("{}")
                        }
                        path == "/api/profiles/profile/preferences" && request.method == HttpMethod.Put -> {
                            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            if (server.rejectPreferences) json("""{"error":"unknown field `remembered_source_reuse`"}""", HttpStatusCode.BadRequest)
                            else {
                                server.preferences = PreferencesSnapshot(server.preferences.revision + 1,
                                    codec.decodeFromJsonElement(body.getValue("preferences")))
                                json(codec.encodeToString(server.preferences))
                            }
                        }
                        path == "/api/profiles/profile/preferences" -> json(codec.encodeToString(server.preferences))
                        path.endsWith("/progress") -> json("{}")
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = remote
        val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", !server.gateway) }
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source),
            sourceTitle = title, preferences = server.preferences, navBack = listOf(BackEntry(Screen.Home)), detailReturnScreen = Screen.Home)
        return controller
    }

    private fun TestScope.play(controller: ApplicationController, positionMillis: Long = 754_000) {
        controller.playSource(source); runCurrent()
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, 1_400_000)); runCurrent()
    }

    @Test fun theLinkOpensSubtitlesAndAudioSettingsWithPlaybackPausedBehindIt() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = controller.state.value.playback
        controller.openPlayerSettings(); runCurrent()
        val state = controller.state.value
        assertEquals(Screen.Settings, state.screen)
        assertEquals("Subtitles & audio", state.settingsEntrySection)
        assertTrue(state.settingsReturnsToPlayer)
        assertTrue(state.paused, "Opening Settings pauses playback")
        assertSame(input, state.playback, "Playback waits behind Settings")
        assertEquals(emptyList(), server.released, "The server lease is kept while Settings is open")
        assertEquals(listOf(Screen.Home), state.navBack.map { it.screen }, "The visit is not a history entry")
        controller.closePlayer()
    }

    @Test fun backReturnsToThePlayerAtTheSamePositionAndResumesPlayback() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = controller.state.value.playback
        controller.observePlaybackFor(input, PlayerFact.Progress(801_500, 1_400_000))
        controller.openPlayerSettings(); runCurrent()
        controller.navigateBack(); runCurrent()
        val state = controller.state.value
        assertEquals(Screen.Player, state.screen, "Back from the visit goes to the player, not Sources or Home")
        assertSame(input, state.playback)
        assertEquals(801_500L, state.playback?.positionMillis, "The player reopens where the viewer left it")
        assertFalse(state.paused)
        assertFalse(state.settingsReturnsToPlayer)
        assertNull(state.settingsEntrySection)
        assertNull(state.error)
        assertEquals(1, server.opens.size, "Returning does not reopen the source")
        assertEquals(listOf(Screen.Home), state.navBack.map { it.screen })
        controller.closePlayer()
    }

    @Test fun aLongSettingsVisitKeepsTheLeaseAlive() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = controller.state.value.playback
        controller.openPlayerSettings(); runCurrent()
        advanceTimeBy(10 * 60_000); runCurrent()
        assertEquals(30, server.heartbeats.count { it == "lease-1" }, "Heartbeats continue every 20 s while Settings is open")
        controller.navigateBack(); runCurrent()
        val state = controller.state.value
        assertEquals(Screen.Player, state.screen)
        assertSame(input, state.playback)
        assertNull(state.error, "No \"playback session ended\" after a long visit")
        assertEquals(1, server.opens.size)
        assertEquals(emptyList(), server.released)
        controller.closePlayer()
    }

    @Test fun aSubtitleSizeAndColourChangedInSettingsReachThePlayer() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = assertNotNull(controller.state.value.playback)
        assertEquals(1.0, input.preferences.subtitle_font_scale)
        controller.openPlayerSettings(); runCurrent()
        val current = assertNotNull(controller.state.value.preferences).preferences
        controller.updatePreferences(current.copy(subtitle_font_scale = 1.5, subtitle_text_color = "#FFFF00"), "Size"); runCurrent()
        assertEquals(1.5, server.preferences.preferences.subtitle_font_scale)
        controller.navigateBack(); runCurrent()
        val playback = assertNotNull(controller.state.value.playback)
        assertSame(input, playback)
        assertEquals(1.5, playback.preferences.subtitle_font_scale, "The reopened player applies the new size")
        assertEquals("#FFFF00", playback.preferences.subtitle_text_color)
        controller.closePlayer()
    }

    @Test fun aRejectedPreferenceSaveSaysWhyOnItsRowAndDoesNotKeepTheRejectedValue() = runTest {
        val server = Server().apply { rejectPreferences = true }
        val controller = controller(server)
        val before = assertNotNull(controller.state.value.preferences)
        controller.updatePreferences(before.preferences.copy(remembered_source_reuse = false), rememberedSourceRow); runCurrent()
        val state = controller.state.value
        assertEquals("$SETTING_NOT_SAVED The server could not complete this request.", state.mutations.failure(preferenceTarget(rememberedSourceRow)))
        assertNull(state.preferencesError, "A rejected save belongs to its row, not to the page")
        assertNull(state.error)
        assertNotSame(before, state.preferences, "The snapshot is republished so settings drafts revert to the last saved value")
        assertEquals(before.revision, state.preferences?.revision)
        assertTrue(requireNotNull(state.preferences).preferences.remembered_source_reuse, "The rejected off value is not kept")
        assertFalse(state.busy)
        controller.closePlayer()
    }

    @Test fun leavingSettingsForAnotherPageEndsPlayback() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        controller.openPlayerSettings(); runCurrent()
        controller.navigate(Screen.Library); runCurrent()
        val state = controller.state.value
        assertNull(state.playback)
        assertFalse(state.settingsReturnsToPlayer)
        assertEquals(listOf("lease-1"), server.released, "Leaving for another page releases the lease")
        controller.navigate(Screen.Settings); runCurrent()
        controller.navigateBack(); runCurrent()
        assertEquals(Screen.Library, controller.state.value.screen)
    }

    @Test fun aLeaseReacquiredDuringTheVisitStaysBehindSettings() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        controller.openPlayerSettings(); runCurrent()
        controller.suspendPlayback(); controller.appForeground(false)
        advanceTimeBy(5 * 60_000); runCurrent()
        server.heartbeat = { lease -> if (lease == "lease-1") HttpStatusCode.Gone else HttpStatusCode.OK }
        controller.resumePlayback(); controller.appForeground(true); runCurrent()
        assertEquals(2, server.opens.size)
        assertEquals(754.0, server.opens[1].getValue("position").jsonPrimitive.double)
        assertEquals(Screen.Settings, controller.state.value.screen, "Re-acquiring the lease must not leave Settings")
        assertTrue(controller.state.value.paused)
        controller.navigateBack(); runCurrent()
        val state = controller.state.value
        assertEquals(Screen.Player, state.screen)
        assertEquals("lease-2", state.playback?.id)
        assertEquals(754_000L, state.playback?.positionMillis)
        assertFalse(state.paused)
        assertNull(state.error)
        controller.closePlayer()
    }

    private fun ApplicationController.changesPreferences(change: ProfilePreferences.() -> ProfilePreferences) =
        updatePreferences(assertNotNull(state.value.preferences).preferences.change(), "Setting")

    private fun JsonObject.number(name: String) = get(name)?.jsonPrimitive?.doubleOrNull

    @Test fun aGatewayFilmIsOpenedAgainAtItsPlaceAfterItsSettings() = runTest {
        for (paused in listOf(false, true)) {
            val server = Server().apply { gateway = true; offsetSeconds = 600.0 }
            val controller = controller(server)
            play(controller, positionMillis = 801_500)
            val input = assertNotNull(controller.state.value.playback)
            assertEquals(600_000L, input.timelineOffsetMillis)
            if (paused) controller.setPlaybackPaused(true)
            controller.openPlayerSettings(); runCurrent()
            controller.changesPreferences { copy(subtitle_font_scale = 1.25) }; runCurrent()
            assertSame(input, controller.state.value.playback)
            controller.navigateBack()
            assertEquals(Screen.Player, controller.state.value.screen)
            assertNull(controller.state.value.playback)
            assertNotNull(controller.state.value.startup, "the opening page covers the wait")
            runCurrent()
            val state = controller.state.value
            val film = assertNotNull(state.playback)
            assertEquals(2, server.opens.size)
            assertEquals(801.5, server.opens[1].number("position"))
            assertEquals(801_500L, film.titlePositionMillis)
            assertEquals(1.25, film.preferences.subtitle_font_scale)
            assertEquals(paused, state.paused)
            assertTrue(film.viewing.returnToTrackSettings)
            assertTrue(film.viewing.shown)
            assertEquals(listOf("lease-1"), server.released)
            controller.closePlayer()
        }
    }

    @Test fun theFilmOpenedAgainKeepsTheTracksThatWerePlaying() = runTest {
        for (change in listOf("nothing", "in Settings", "in the player")) for (subtitle in listOf(null, 7)) {
            val server = Server().apply { gateway = true; subtitleIndex = subtitle }
            val controller = controller(server)
            play(controller)
            if (change == "in the player") { controller.rememberAudioLanguage("en"); runCurrent() }
            controller.openPlayerSettings(); runCurrent()
            if (change == "in Settings") { controller.changesPreferences { copy(preferred_audio_language = "en", subtitle_mode = "never") }; runCurrent() }
            val chosen = controller.state.value.preferences?.preferences
            controller.navigateBack(); runCurrent()
            assertEquals(3.0, server.opens[1].number("audio_track"), change)
            assertEquals(subtitle?.toDouble(), server.opens[1].number("subtitle_track"), change)
            assertNull(server.opens[1]["subtitles_off"])
            assertEquals(ProfilePreferences().preferred_audio_language, assertNotNull(controller.state.value.playback).preferences.preferred_audio_language)
            assertEquals(chosen, controller.state.value.preferences?.preferences)
            controller.closePlayer()
        }
    }

    @Test fun aFilmLeftForTheAddonsPageWaitsAtItsPlaceWithTheLanguagesChosenThere() = runTest {
        for (languages in listOf(false, true)) {
            val server = Server().apply { gateway = true }
            val controller = controller(server)
            play(controller, positionMillis = 801_500)
            controller.openPlayerAddons(); runCurrent()
            if (languages) { controller.changesPreferences { copy(preferred_audio_language = "en") }; runCurrent() }
            controller.navigateBack(); runCurrent()
            val state = controller.state.value
            assertEquals(801.5, server.opens[1].number("position"))
            assertEquals(if (languages) null else 3.0, server.opens[1].number("audio_track"))
            assertEquals(if (languages) "en" else null, state.playback?.preferences?.preferred_audio_language)
            assertTrue(state.paused)
            assertFalse(controller.pausedByViewer())
            assertFalse(assertNotNull(state.playback).viewing.returnToTrackSettings)
            controller.closePlayer()
        }
    }

    @Test fun aFilmThatCannotComeBackKeepsItsPlaceItsTracksAndThePanel() = runTest {
        for (addons in listOf(false, true)) for (paused in listOf(false, true)) {
            val server = Server().apply { gateway = true; subtitleIndex = 7 }
            val controller = controller(server)
            play(controller, positionMillis = 801_500)
            if (paused) controller.setPlaybackPaused(true)
            if (addons) controller.openPlayerAddons() else controller.openPlayerSettings()
            runCurrent()
            server.refused = true
            controller.navigateBack(); runCurrent()
            assertEquals(PlaybackFailure.NotReopened, controller.state.value.playbackFailure)
            assertTrue(assertNotNull(controller.state.value.openFailureDescription()).endsWith("continue from 13:21."))
            server.refused = false
            controller.tryPlaybackAgain(); runCurrent()
            val state = controller.state.value
            assertEquals(listOf(801.5, 801.5), server.opens.drop(1).map { it.number("position") })
            assertEquals(3.0, server.opens[2].number("audio_track"))
            assertEquals(7.0, server.opens[2].number("subtitle_track"))
            assertEquals(801_500L, state.playback?.titlePositionMillis)
            assertEquals(!addons, state.playback?.viewing?.returnToTrackSettings)
            assertEquals(paused, state.paused, "add-ons $addons")
            controller.closePlayer()
        }
    }

    @Test fun anotherSourcePickedWhileTheFilmComesBackStartsAtThePlaceOfTheFilm() = runTest {
        for (addons in listOf(false, true)) for (paused in listOf(false, true)) {
            val server = Server().apply { gateway = true }
            val controller = controller(server)
            play(controller, positionMillis = 801_500)
            controller.updateState { it.copy(sources = listOf(source, other)) }
            if (paused) controller.setPlaybackPaused(true)
            if (addons) controller.openPlayerAddons() else controller.openPlayerSettings()
            runCurrent()
            val held = CompletableDeferred<Unit>()
            server.held = held
            controller.navigateBack(); runCurrent()
            assertNull(controller.state.value.playback)
            server.held = null
            controller.chooseAnotherSource(); controller.pickPlayerSource(other); runCurrent()
            val state = controller.state.value
            assertEquals(other.id, state.playingSource?.id)
            assertEquals(801.5, server.opens.last().number("position"))
            assertEquals(801_500L, state.playback?.titlePositionMillis)
            assertEquals(paused, state.paused, "add-ons $addons")
            controller.closePlayer()
        }
    }

    @Test fun anInlineSettingSavesToTheProfileWithoutReopeningThePlayer() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = assertNotNull(controller.state.value.playback)
        val current = assertNotNull(controller.state.value.preferences).preferences
        controller.savePlaybackPreferences(current.copy(subtitle_font_scale = 1.25, subtitle_background_color = "#B3000000", subtitle_mode = "foreign")); runCurrent()
        assertEquals(1.25, server.preferences.preferences.subtitle_font_scale)
        assertEquals("#B3000000", server.preferences.preferences.subtitle_background_color)
        assertEquals("foreign", server.preferences.preferences.subtitleMode)
        assertSame(input, controller.state.value.playback, "The inline setting never reopens the stream")
        assertNull(controller.state.value.preferencesError)
        controller.closePlayer()
    }

    @Test fun anInlineRefusalRestoresTheLastCaptionStyleAndKeepsThePlayer() = runTest {
        val server = Server().apply { rejectPreferences = true }
        val controller = controller(server)
        play(controller)
        val original = assertNotNull(controller.state.value.preferences).preferences
        val input = assertNotNull(controller.state.value.playback)
        controller.savePlaybackPreferences(original.copy(subtitle_font_scale = 1.25))
        runCurrent()
        assertEquals(original, controller.state.value.preferences?.preferences)
        val refusal = assertNotNull(controller.state.value.mutations.failed(preferenceTarget(PLAYER_SETTINGS_TARGET)))
        assertTrue(refusal.reason.startsWith("Couldn't save this setting."))
        assertFalse(refusal.canRetry)
        assertSame(input, controller.state.value.playback)
        controller.closePlayer()
    }

    @Test fun theLinkDoesNothingWithoutAPlayer() = runTest {
        val server = Server()
        val controller = controller(server)
        controller.openPlayerSettings(); runCurrent()
        assertEquals(Screen.Sources, controller.state.value.screen)
        assertFalse(controller.state.value.settingsReturnsToPlayer)
    }
}
