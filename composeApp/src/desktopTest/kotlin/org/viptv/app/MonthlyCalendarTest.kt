package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.viptv.app.components.BottomNavigation
import org.viptv.app.components.SideNavigation
import org.viptv.app.components.TabletNavigation
import org.viptv.app.components.TopNavigation
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.appDateClock
import org.viptv.app.connection.calendarAll
import org.viptv.app.connection.calendarMonthWindow
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.calendar.CALENDAR_TYPE_ALL
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarSource
import org.viptv.app.features.calendar.actionLabel
import org.viptv.app.preview.PreviewData
import org.viptv.app.resources.Res
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.calendarMonth
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigate
import org.viptv.app.state.openCalendarEntry
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class MonthlyCalendarTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    @get:Rule val clock = MergedCalendarWire.fixedClock()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun art(name: String) = Res.getUri("files/ui-preview/$name")

    private fun addonEntry(
        id: String,
        seriesId: String,
        kind: String,
        title: String,
        date: String,
        season: Int?,
        episode: Int,
        episodeTitle: String,
        watched: Boolean = false,
        poster: String? = null,
        cardPoster: String? = poster,
    ): JsonObject = buildJsonObject {
        val epId = if (season != null) "$seriesId:$season:$episode" else "$seriesId:$episode"
        put("id", id)
        put("date", date)
        put("released", date)
        put("item_id", seriesId)
        put("media_type", kind)
        put("title", title)
        poster?.let { put("poster", it) }
        put("video_id", epId)
        put("watched", watched)
        season?.let { put("season", it) }
        put("episode", episode)
        put("episode_title", episodeTitle)
        put("source", "library")
        put("card", buildJsonObject {
            put("identity", buildJsonObject {
                put("id", seriesId); put("kind", kind); put("ids", buildJsonArray {})
            })
            put("provider_id", "stremio")
            put("title", title)
            put("badges", buildJsonArray {})
            cardPoster?.let { put("poster", it) }
            put("description", "$title episode guide.")
            put("metadata_origin", buildJsonObject { put("provider_id", "stremio") })
        })
        put("episode_card", buildJsonObject {
            put("identity", buildJsonObject {
                put("id", epId); put("kind", kind); put("ids", buildJsonArray {})
                put("episode", buildJsonObject {
                    put("order", "aired")
                    season?.let { put("season", it) }
                    put("episode", episode)
                })
            })
            put("parent_identity", buildJsonObject {
                put("id", seriesId); put("kind", kind); put("ids", buildJsonArray {})
            })
            put("provider_id", "stremio")
            put("title", episodeTitle)
            put("badges", buildJsonArray {})
            put("metadata_origin", buildJsonObject { put("provider_id", "stremio") })
        })
    }

    private fun pageJson(entries: List<JsonObject>, nextCursor: String? = null, complete: Boolean = true): String =
        buildJsonObject {
            put("entries", JsonArray(entries))
            nextCursor?.let { put("next_cursor", it) }
            put("complete", complete)
            put("sources", JsonArray(listOf(JsonPrimitive("library"))))
        }.toString()

    @Test fun monthlyWindowHandlesLeapYearAndMonthBoundariesCleanly() {
        val previous = appDateClock
        try {
            val zone = ZoneId.systemDefault()
            appDateClock = Clock.fixed(LocalDate.of(2024, 1, 31).atTime(LocalTime.NOON).atZone(zone).toInstant(), zone)
            val jan = calendarMonthWindow(0)
            assertEquals("2024-01", jan.month)
            assertEquals("January 2024", jan.monthLabel)
            assertEquals("2024-01-01", jan.start)
            assertEquals("2024-01-31", jan.end)
            assertEquals(31, jan.days.size)
            assertEquals("Today", jan.days.last().label)

            val feb = calendarMonthWindow(1)
            assertEquals("2024-02", feb.month)
            assertEquals("February 2024", feb.monthLabel)
            assertEquals("2024-02-29", feb.end)
            assertEquals(29, feb.days.size)
            assertTrue(feb.days.none { it.label == "Today" })

            val dec = calendarMonthWindow(-1)
            assertEquals("2023-12", dec.month)
            assertEquals("December 2023", dec.monthLabel)
            assertEquals("2023-12-01", dec.start)
            assertEquals("2023-12-31", dec.end)
        } finally {
            appDateClock = previous
        }
    }

    @Test fun fetchesActiveMonthWithPaginationAndParsesWatchedAndAnimeEntries() = runBlocking {
        val seenRequests = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            seenRequests += "${request.url.encodedPath}?${request.url.encodedQuery}"
            val skip = request.url.parameters["skip"]
            assertEquals("2026-10", request.url.parameters["month"])
            assertEquals("all", request.url.parameters["type"])
            val body = when (skip) {
                "0" -> pageJson(
                    listOf(
                        addonEntry("ep-1", "tt1111111", "series", "Slow Horses", "2026-10-14T18:00:00Z", 5, 3, "London Rules", watched = true, poster = art("poster3.jpg"), cardPoster = null),
                    ),
                    nextCursor = "1",
                    complete = false,
                )
                "1" -> pageJson(
                    listOf(
                        addonEntry("ep-2", "kitsu:999", "anime", "Frieren", "2026-10-20T14:00:00Z", null, 12, "A Real Hero", watched = false, poster = art("poster4.jpg")),
                    ),
                    complete = true,
                )
                else -> error("Unexpected skip=$skip")
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "owner", preferences = PreferencesSnapshot())
        }
        try {
            controller.navigate(Screen.Calendar)
            requireNotNull(controller.job).join()
            assertEquals(2, seenRequests.size)
            assertTrue(seenRequests.first().contains("month=2026-10"))
            assertEquals("October 2026", controller.state.value.calendarMonthLabel)
            val entries = controller.state.value.calendarEntries
            assertEquals(listOf("ep-1", "ep-2"), entries.map { it.id })
            assertTrue(entries[0].watched)
            assertEquals(art("poster3.jpg"), entries[0].card.poster)
            assertEquals("series", entries[0].mediaType)
            assertFalse(entries[1].watched)
            assertEquals("anime", entries[1].mediaType)
            assertEquals("Episode 12 · A Real Hero", entries[1].subtitle)
            assertNotNull(entries[1].episodeCard)
            assertEquals("Find E12", entries[1].copy(aired = true).actionLabel())
        } finally {
            remote.close()
        }
    }

    @Test fun fallsBackToStartAndEndWhenOlderBackendRejectsMonthParameter() = runBlocking {
        val queries = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            queries += request.url.encodedQuery
            if (request.url.parameters["month"] != null) {
                return@MockEngine respond(
                    """{"error":"Failed to deserialize query string: unknown field `month`"}""",
                    HttpStatusCode.BadRequest,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
            assertEquals("2026-10-01", request.url.parameters["start"])
            assertEquals("2026-10-31", request.url.parameters["end"])
            val body = pageJson(listOf(
                addonEntry("ep-1", "tt1111111", "series", "Slow Horses", "2026-10-14T18:00:00Z", 5, 3, "London Rules", watched = false),
            ))
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            val read = remote.calendarAll(calendarMonthWindow(0))
            assertEquals(2, queries.size)
            assertTrue(queries[0].contains("month=2026-10"))
            assertTrue(queries[1].contains("start=2026-10-01") && queries[1].contains("end=2026-10-31"))
            assertEquals(listOf("ep-1"), read.entries.map { it.id })
        } finally {
            remote.close()
        }
    }

    @Test fun switchingMonthsAndResettingToTodayFetchesExpectedMonthsAndOpensEpisodeDetails() = runBlocking {
        val monthsRequested = EngineRequests<String?>()
        val detailPaths = EngineRequests<String>()
        val animeCard = Card(MediaIdentity("kitsu:999", "anime", emptyList()), provider_id = "stremio", title = "Frieren", badges = emptyList(), metadata_origin = MetadataOrigin("stremio"))
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            when {
                path == "/api/calendar" -> {
                    val m = request.url.parameters["month"]
                    monthsRequested += m
                    val body = when (m) {
                        "2026-10" -> pageJson(listOf(addonEntry("oct-1", "tt1111111", "series", "Slow Horses", "2026-10-14T18:00:00Z", 5, 3, "London Rules", watched = true)))
                        "2026-11" -> pageJson(listOf(addonEntry("nov-1", "kitsu:999", "anime", "Frieren", "2026-11-05T14:00:00Z", null, 15, "Smell of Trouble", watched = false)))
                        "2026-09" -> pageJson(listOf(addonEntry("sep-1", "tt2222222", "series", "Andor", "2026-09-21T19:00:00Z", 2, 1, "One Year Later", watched = true)))
                        else -> pageJson(emptyList())
                    }
                    respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                path.startsWith("/api/meta/") -> {
                    detailPaths += path
                    respond(Json.encodeToString(DetailSnapshot(animeCard, episodes = emptyList())), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "owner", preferences = PreferencesSnapshot())
        }
        try {
            controller.navigate(Screen.Calendar); requireNotNull(controller.job).join()
            assertEquals("October 2026", controller.state.value.calendarMonthLabel)
            assertEquals(listOf("oct-1"), controller.state.value.calendarEntries.map { it.id })

            controller.calendarMonth(1); requireNotNull(controller.job).join()
            assertEquals(1, controller.state.value.calendarMonth)
            assertEquals("November 2026", controller.state.value.calendarMonthLabel)
            val novEntry = controller.state.value.calendarEntries.single()
            assertEquals("nov-1", novEntry.id)

            controller.calendarMonth(-1); requireNotNull(controller.job).join()
            assertEquals(0, controller.state.value.calendarMonth)
            assertEquals("October 2026", controller.state.value.calendarMonthLabel)

            controller.calendarMonth(-1); requireNotNull(controller.job).join()
            assertEquals(-1, controller.state.value.calendarMonth)
            assertEquals("September 2026", controller.state.value.calendarMonthLabel)
            assertEquals(listOf("sep-1"), controller.state.value.calendarEntries.map { it.id })

            controller.calendarMonth(0); requireNotNull(controller.job).join()
            assertEquals(0, controller.state.value.calendarMonth)
            assertEquals(listOf<String?>("2026-10", "2026-11", "2026-10", "2026-09", "2026-10"), monthsRequested.toList())

            controller.openCalendarEntry(novEntry)
            requireNotNull(controller.job).join()
            assertEquals(Screen.Details, controller.state.value.screen)
            assertEquals(novEntry.episodeCard, controller.state.value.calendarEpisode)
            assertEquals(listOf("/api/meta/anime/kitsu:999"), detailPaths.toList())
        } finally {
            remote.close()
        }
    }

    @Test fun calendarNavigationEntryIsVisibleAcrossAllNavigationSurfaces() {
        val surfaces = listOf(
            "Desktop SideNavigation" to Triple(1280, 800, false),
            "Web TopNavigation" to Triple(1280, 800, false),
            "Phone BottomNavigation" to Triple(390, 844, false),
            "Tablet TabletNavigation" to Triple(1024, 768, false),
            "TV TvNavigation" to Triple(1920, 1080, true),
        )
        for ((name, dims) in surfaces) {
            val (width, height, tv) = dims
            var navigated: Screen? = null
            val scene = uiScene(width, height) {
                ViptvTheme(tv) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        when (name) {
                            "Desktop SideNavigation" -> SideNavigation(Screen.Home) { navigated = it }
                            "Web TopNavigation" -> TopNavigation(Screen.Home, television = false, navigate = { navigated = it })
                            "Phone BottomNavigation" -> BottomNavigation(Screen.Home) { navigated = it }
                            "Tablet TabletNavigation" -> TabletNavigation(Screen.Home, PreviewData.profile) { navigated = it }
                            else -> TopNavigation(Screen.Home, television = true, navigate = { navigated = it }, profile = PreviewData.profile)
                        }
                    }
                }
            }
            try {
                repeat(15) { scene.renderFrame((it + 1) * FRAME_NANOS) }
                val node = nodes(scene).firstOrNull { text(it).contains("Calendar") && it.config.contains(SemanticsActions.OnClick) }
                assertNotNull(node, "$name must expose a clickable Calendar entry")
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), "$name Calendar click works")
                assertEquals(Screen.Calendar, navigated, "$name navigates to Screen.Calendar")
            } finally {
                scene.close()
            }
        }
    }

    @Test fun monthlyUiSwitchesMonthsHighlightsTodaySurfacesWatchedAndRendersCleanly() {
        val octPage = pageJson(listOf(
            addonEntry("oct-1", "tt1111111", "series", "Slow Horses", "2026-10-14T15:00:00Z", 5, 3, "London Rules", watched = true, poster = art("poster3.jpg")),
            addonEntry("oct-2", "kitsu:999", "anime", "Frieren", "2026-10-14T22:00:00Z", null, 12, "A Real Hero", watched = false, poster = art("poster4.jpg")),
            addonEntry("oct-3", "tt3333333", "series", "The Pitt", "2026-10-18T20:00:00Z", 2, 7, "Night Shift", watched = false, poster = art("poster5.jpg")),
            addonEntry("oct-4", "tt4444444", "series", "Andor", "2026-10-10T18:00:00Z", 2, 4, "Ever Been to Ghorman?", watched = true, poster = art("poster1.jpg")),
        ))
        val novPage = pageJson(listOf(
            addonEntry("nov-1", "kitsu:999", "anime", "Frieren", "2026-11-05T14:00:00Z", null, 15, "Smell of Trouble", watched = false, poster = art("poster4.jpg")),
            addonEntry("nov-2", "tt1111111", "series", "Slow Horses", "2026-11-12T18:00:00Z", 5, 7, "Bad Actors", watched = false, poster = art("poster3.jpg")),
        ))
        val captureDir = System.getenv("VIPTV_MONTHLY_CAPTURE_DIR")?.let(::File)
        val layouts = listOf(
            Quad("phone-390", 390, 844, false),
            Quad("desktop-1280", 1280, 800, false),
            Quad("desktop-1440", 1440, 900, false),
            Quad("tv-1920", 1920, 1080, true),
        )
        for ((name, width, height, tv) in layouts) {
            val clock = ControllerClock()
            val client = clock.server { request ->
                val body = when (request.url.parameters["month"]) {
                    "2026-11" -> novPage
                    else -> octPage
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
            val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
            val controller = ApplicationController(clock.scope, store).also {
                it.connection = remote
                it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = PreviewData.profile.id,
                    profiles = PreviewData.profiles, home = PreviewData.home, preferences = PreferencesSnapshot())
            }
            var previousLoader: ImageLoader? = null
            var appLoader: ImageLoader? = null
            val scene = uiScene(width, height) {
                val context = LocalPlatformContext.current
                remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
                App(television = tv, desktopChrome = !tv && width >= 1200, providedController = controller, manageControllerLifecycle = false)
                appLoader = SingletonImageLoader.get(context)
            }
            try {
                var frame = 0L
                fun frames(count: Int = 20) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
                fun capture(dir: File, file: String) {
                    scene.render(frame++ * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, file).writeBytes(it.bytes) } }
                    pumpSceneEvents()
                }
                fun until(what: String, cond: () -> Boolean) {
                    frame = scene.renderUntil(clock, from = frame, what = { "$name: $what; texts=" + nodes(scene).map(::text).filter(String::isNotBlank) }, condition = cond)
                }
                clock.act { controller.navigate(Screen.Calendar) }
                until("October calendar loaded") { controller.state.value.calendarEntries.size == 4 && !controller.state.value.busy }
                frames(25)

                val allTexts = nodes(scene).map(::text)
                assertTrue(allTexts.any { it.contains("October 2026") }, "$name: shows active month label")
                assertTrue(allTexts.any { it.contains("Slow Horses") }, "$name: shows today's watched series")
                assertTrue(allTexts.any { it.contains("Frieren") }, "$name: shows today's anime episode")
                assertTrue(allTexts.any { it.contains("Watched") }, "$name: surfaces Watched state")

                captureDir?.let { dir ->
                    dir.mkdirs()
                    capture(dir, "calendar-$name-october.png")
                }

                if (!tv && width >= 1200) {
                    val allMonthTab = nodes(scene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && text(it) == "All month" }
                    assertTrue(allMonthTab.config[SemanticsActions.OnClick].action!!.invoke())
                    frames(20)
                    assertTrue(nodes(scene).any { text(it).contains("The Pitt") }, "$name: All month agenda shows Oct 18 release")
                    captureDir?.let { dir -> capture(dir, "calendar-$name-all-month.png") }
                }

                val nextChip = nodes(scene).single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Next month") == true && it.config.contains(SemanticsActions.OnClick) }
                assertTrue(nextChip.config[SemanticsActions.OnClick].action!!.invoke())
                until("November calendar loaded") { controller.state.value.calendarMonth == 1 && controller.state.value.calendarEntries.size == 2 && !controller.state.value.busy }
                frames(25)
                assertTrue(nodes(scene).any { text(it).contains("November 2026") }, "$name: switched to November 2026")
                assertTrue(nodes(scene).any { text(it).contains("Smell of Trouble") }, "$name: shows November episode")

                val todayChip = nodes(scene).first { text(it) == "Today" && it.config.getOrNull(SemanticsProperties.Role) != Role.Tab && it.config.contains(SemanticsActions.OnClick) }
                assertTrue(todayChip.config[SemanticsActions.OnClick].action!!.invoke())
                until("Today reset back to October") { controller.state.value.calendarMonth == 0 && controller.state.value.calendarEntries.size == 4 && !controller.state.value.busy }
                frames(20)
                assertTrue(nodes(scene).any { text(it).contains("October 2026") }, "$name: Today resets back to October 2026")
            } finally {
                scene.close(); controller.disconnect(); clock.close(); remote.close()
                appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
            }
        }
    }

    @Test fun phoneKeepsSwitchingMonthsAfterReturningToToday() {
        fun month(prefix: String, days: IntRange) = pageJson(days.map { addonEntry("$prefix-$it", "tt$it", "series", "Show $it", "$prefix-1${it}T15:00:00Z", 5, it, "Episode $it") })
        val october = month("2026-10", 1..4)
        val november = month("2026-11", 1..2)
        val clock = ControllerClock()
        val remote = RemoteConnection("https://watch.example", store, clock.server { request ->
            respond(if (request.url.parameters["month"] == "2026-11") november else october, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = false)
        val controller = ApplicationController(clock.scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Calendar, selectedProfile = PreviewData.profile.id,
                profiles = PreviewData.profiles, home = PreviewData.home, preferences = PreferencesSnapshot())
        }
        val scene = uiScene(390, 844) {
            App(television = false, desktopChrome = false, providedController = controller, manageControllerLifecycle = false)
        }
        try {
            var frame = 0L
            for ((change, label) in listOf(0 to "October 2026", 1 to "November 2026", -1 to "October 2026", 1 to "November 2026")) {
                clock.act { controller.calendarMonth(change) }
                frame = scene.renderUntil(clock, from = frame, what = { "$label; texts=" + nodes(scene).map(::text).filter(String::isNotBlank) }) {
                    !controller.state.value.busy && nodes(scene).any { text(it).contains(label) }
                }
                repeat(25) { scene.renderFrame(frame++ * FRAME_NANOS) }
            }
        } finally {
            scene.close(); controller.disconnect(); clock.close(); remote.close()
        }
    }

    private data class Quad(val name: String, val width: Int, val height: Int, val tv: Boolean)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
}
