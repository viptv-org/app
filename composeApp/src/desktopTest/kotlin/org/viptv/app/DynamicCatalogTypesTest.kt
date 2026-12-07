package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.browse.BrowserBrowseRoute
import org.viptv.app.features.browse.browseFacets
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class DynamicCatalogTypesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val available = FeatureAvailability("Available")
    private val unsupported = FeatureAvailability("Unsupported")
    private val posters = PreviewData.posters.map { it.copy(poster = null) }

    @Test fun availableTypesAndTypeControlDeriveDynamicallyFromMediaTypesAndCatalogs() {
        val hardcodedServerType = QueryControl(
            id = "type",
            label = "Type",
            kind = ControlKind.SINGLECHOICE,
            required = false,
            choices = listOf(Choice("movie", "Movies"), Choice("series", "TV Shows")),
        )
        val controls = DiscoveryControls(
            provider_id = "stremio",
            media_types = listOf("movie", "series"),
            controls = listOf(hardcodedServerType),
            catalogs = listOf(
                DiscoveryCatalog("top", "Popular", "movie", "addon:1", 1, connection_name = "Cinemeta"),
                DiscoveryCatalog("aiometadata.anime.top", "Top Anime", "anime", "addon:7", 7, connection_name = "AIOMetadata"),
                DiscoveryCatalog("docs.featured", "Featured", "documentary", "addon:8", 8, connection_name = "DocStream"),
            ),
            discovery = available,
            search = available,
            filters = available,
            calendar = unsupported,
        )

        assertEquals(listOf("movie", "series", "anime", "documentary"), controls.availableTypes())
        assertTrue(controls.hasMediaType("anime"))
        assertTrue(controls.hasMediaType("documentary"))

        val facets = browseFacets(controls, BrowseQuery("movie", "top", "addon:1"), showType = true)
        val typeControl = facets.single { it.id == "type" }
        assertEquals(
            listOf("movie" to "Movies", "series" to "TV Shows", "anime" to "Anime", "documentary" to "Documentary"),
            typeControl.choices.map { it.value to it.label },
        )

        // Dedicated pages (showType = false) hide the Type facet.
        assertTrue(browseFacets(controls, BrowseQuery("anime", "aiometadata.anime.top", "addon:7"), showType = false).none { it.id == "type" })
    }

    @Test fun discoverShowsDynamicAnimeTypeDropdownAndSwitchesToAnimeCatalogs() {
        val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, listOf(Choice("action", "Action"), Choice("isekai", "Isekai")))
        val movieCatalog = DiscoveryCatalog("top", "Popular", "movie", "addon:1", 1, connection_name = "Cinemeta")
        val animePopular = DiscoveryCatalog("aiometadata.anime.popular", "Popular", "anime", "addon:7", 7, controls = listOf(genre), connection_name = "AIOMetadata")
        val animeTrending = DiscoveryCatalog("aiometadata.anime.trending", "Trending", "anime", "addon:7", 7, controls = listOf(genre), connection_name = "AIOMetadata")
        val controls = DiscoveryControls(
            provider_id = "stremio",
            media_types = listOf("movie", "series", "anime"),
            controls = emptyList(),
            catalogs = listOf(movieCatalog, animePopular, animeTrending),
            discovery = available,
            search = available,
            filters = available,
            calendar = unsupported,
        )

        var query by mutableStateOf(BrowseQuery("movie", "top", "addon:1"))
        val changes = mutableListOf<String>()
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            ViptvTheme(false, pointer = true) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    BrowseScreen(
                        screen = Screen.Discover,
                        home = null,
                        television = false,
                        open = {},
                        loadedCards = posters,
                        controls = controls,
                        query = query,
                        filterChanged = { id, value ->
                            changes += "$id=$value"
                            if (id == "type") query = BrowseQuery(value).withDefaultCatalog(controls)
                        },
                        applyQuery = { query = it },
                    )
                }
            }
        }
        try {
            var frame = 0L
            fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
            fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
            fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
            fun triggers() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList }
                .sortedBy { it.boundsInRoot.left }.map(::text)
            fun options() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
                .sortedBy { it.boundsInRoot.top }.map { it.config.getOrNull(SemanticsProperties.Text).orEmpty().first().text }

            frames()
            assertEquals(listOf("Type: Movies", "Catalog: Popular Movies"), triggers())

            val typeTrigger = nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && text(it) == "Type: Movies" }
            assertTrue(typeTrigger.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
            assertEquals(listOf("Movies", "Series", "Anime"), options())

            val animeOption = nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton && text(it) == "Anime" }
            assertTrue(animeOption.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
            assertEquals(listOf("type=anime"), changes)
            assertEquals("anime", query.type)
            assertEquals("aiometadata.anime.popular", query.catalog)
            assertEquals(listOf("Type: Anime", "Catalog: Popular Anime", "Genre: Any"), triggers())

            val catalogTrigger = nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && text(it) == "Catalog: Popular Anime" }
            assertTrue(catalogTrigger.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
            assertEquals(listOf("Popular Anime", "Trending Anime"), options())
        } finally { scene.close() }
    }

    @Test fun controllerBrowseSwitchesDiscoverToDynamicAnimeTypeAndSendsAddonId() = runBlocking<Unit> {
        val requests = EngineRequests<Url>()
        val animeCard = Card(MediaIdentity("kitsu:42", "series", emptyList()), provider_id = "addon:7", title = "Frieren", badges = emptyList())
        val client = HttpClient(MockEngine { request ->
            requests += request.url
            val body = when (request.url.encodedPath) {
                "/api/discovery-controls" -> when (request.url.parameters["type"]) {
                    "anime" -> Json.encodeToString(DiscoveryControls(
                        provider_id = "stremio",
                        media_types = listOf("movie", "series", "anime"),
                        controls = emptyList(),
                        catalogs = listOf(DiscoveryCatalog("aiometadata.anime.top", "Top Anime", "anime", "addon:7", 7, connection_name = "AIOMetadata")),
                        discovery = available, search = available, filters = available, calendar = unsupported,
                    ))
                    else -> Json.encodeToString(DiscoveryControls(
                        provider_id = "stremio",
                        media_types = listOf("movie", "series", "anime"),
                        controls = emptyList(),
                        catalogs = listOf(DiscoveryCatalog("top", "Popular", "movie", "addon:1", 1, connection_name = "Cinemeta")),
                        discovery = available, search = available, filters = available, calendar = unsupported,
                    ))
                }
                "/api/discover" -> Json.encodeToString(CatalogPage(cards = listOf(animeCard), complete = true))
                else -> return@MockEngine respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val controller = ApplicationController(this, store)
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.connection = remote
        controller.mutable.value = ApplicationState(
            screen = Screen.Discover,
            selectedProfile = "12",
            browsingConfiguration = BrowsingConfiguration(
                ProfileConfiguration(Scope("server", "1", "12", 1), ExecutionMode.SERVER, "Parent", browsing_plugin = "stremio", assignments = emptyList()),
                emptyList(),
            ),
        )
        try {
            controller.browseFilter("type", "anime")
            controller.job?.join()
            val state = controller.state.value
            assertNull(state.error, "Unexpected browse error: ${state.error}")
            assertEquals("anime", state.browseQuery.type)
            assertEquals("aiometadata.anime.top", state.browseQuery.catalog)
            assertEquals("addon:7", state.browseQuery.connection_id)
            assertTrue(state.animeAvailable, "Stremio addon providing anime exposes Anime page dynamically")
            assertEquals(listOf("Frieren"), state.browseCards.map { it.title })
            val discover = requests.last { it.encodedPath == "/api/discover" }
            assertEquals("anime", discover.parameters["type"])
            assertEquals("aiometadata.anime.top", discover.parameters["catalog"])
            assertEquals("7", discover.parameters["addon_id"])
        } finally { remote.close() }
    }

    @Test fun discoverFallsBackToFirstAvailableAddonTypeWhenDefaultMovieIsAbsent() = runBlocking<Unit> {
        val requests = EngineRequests<Url>()
        val animeCard = Card(MediaIdentity("kitsu:99", "anime", emptyList()), provider_id = "addon:7", title = "Dungeon Meshi", badges = emptyList())
        val client = HttpClient(MockEngine { request ->
            requests += request.url
            val body = when (request.url.encodedPath) {
                "/api/discovery-controls" -> Json.encodeToString(DiscoveryControls(
                    provider_id = "stremio",
                    media_types = listOf("anime"),
                    controls = emptyList(),
                    catalogs = listOf(DiscoveryCatalog("aiometadata.anime.only", "Anime Only", "anime", "addon:7", 7, connection_name = "AIOMetadata")),
                    discovery = available, search = available, filters = available, calendar = unsupported,
                ))
                "/api/discover" -> Json.encodeToString(CatalogPage(cards = listOf(animeCard), complete = true))
                else -> return@MockEngine respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val controller = ApplicationController(this, store)
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        try {
            controller.navigate(Screen.Discover)
            controller.job?.join()
            val state = controller.state.value
            assertNull(state.error, "Unexpected browse error: ${state.error}")
            assertEquals("anime", state.browseQuery.type)
            assertEquals("aiometadata.anime.only", state.browseQuery.catalog)
            assertEquals(listOf("Dungeon Meshi"), state.browseCards.map { it.title })
            assertTrue(state.animeAvailable)
        } finally { remote.close() }
    }

    @Test fun browserAnimeRouteKeepsAddonReturnedAnimeCardsRegardlessOfCardKind() {
        val card = Card(MediaIdentity("kitsu:42", "series", emptyList()), provider_id = "addon:7", title = "Frieren", badges = emptyList())
        val controls = DiscoveryControls(
            provider_id = "stremio",
            media_types = listOf("movie", "series", "anime"),
            controls = emptyList(),
            catalogs = listOf(DiscoveryCatalog("aiometadata.anime.top", "Top Anime", "anime", "addon:7", 7, connection_name = "AIOMetadata")),
            discovery = available,
            search = available,
            filters = available,
            calendar = unsupported,
        )
        val state = ApplicationState(
            screen = Screen.Anime,
            selectedProfile = "12",
            browseQuery = BrowseQuery("anime", "aiometadata.anime.top", "addon:7"),
            browseControls = controls,
            browseCards = listOf(card),
        )
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val controller = ApplicationController(scope)
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            ViptvTheme(false, pointer = true) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    BrowserBrowseRoute(state, controller)
                }
            }
        }
        try {
            var frame = 0L
            repeat(20) { scene.render(frame++ * 16_666_667L).close() }
            fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
            val texts = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { s -> s.text } }
            assertTrue("Frieren" in texts, "Web Anime page displays addon anime cards even if identity.kind is series: $texts")
        } finally {
            scene.close()
        }
    }

    @Test fun localAiometadataManifestSupportsDynamicAnimeDiscoveryAndBrowse() = runBlocking<Unit> {
        val manifest = buildJsonObject {
            put("id", "aiometadata")
            put("name", "AIOMetadata")
            put("version", "1.0.0")
            putJsonArray("resources") { add(kotlinx.serialization.json.JsonPrimitive("catalog")); add(kotlinx.serialization.json.JsonPrimitive("meta")) }
            putJsonArray("catalogs") {
                repeat(35) { index ->
                    add(buildJsonObject {
                        put("id", "movie.cat.$index"); put("name", "Movie $index"); put("type", "movie")
                        putJsonArray("extra") { add(buildJsonObject { put("name", "skip") }) }
                    })
                }
                repeat(30) { index ->
                    add(buildJsonObject {
                        put("id", "series.cat.$index"); put("name", "Series $index"); put("type", "series")
                        putJsonArray("extra") { add(buildJsonObject { put("name", "skip") }) }
                    })
                }
                add(buildJsonObject {
                    put("id", "anime.popular"); put("name", "Popular Anime"); put("type", "anime")
                    putJsonArray("extra") {
                        add(buildJsonObject { put("name", "skip") })
                        add(buildJsonObject { put("name", "search") })
                    }
                })
                add(buildJsonObject {
                    put("id", "anime.genres"); put("name", "Anime by Genre"); put("type", "anime")
                    putJsonArray("extra") {
                        add(buildJsonObject {
                            put("name", "genre"); put("isRequired", true)
                            putJsonArray("options") {
                                add(kotlinx.serialization.json.JsonPrimitive("Action"))
                                add(kotlinx.serialization.json.JsonPrimitive("Slice of Life"))
                            }
                        })
                        add(buildJsonObject { put("name", "skip") })
                    }
                })
                add(buildJsonObject {
                    put("id", "anime.seasonal"); put("name", "Seasonal Anime"); put("type", "anime")
                    putJsonArray("extra") {
                        add(buildJsonObject { put("name", "genre"); put("isRequired", true); put("default", "Current") })
                        add(buildJsonObject { put("name", "skip") })
                    }
                })
                add(buildJsonObject {
                    put("id", "calendar-videos"); put("name", "Calendar"); put("type", "series")
                    putJsonArray("extra") {
                        add(buildJsonObject {
                            put("name", "calendarVideosIds"); put("isRequired", true); put("optionsLimit", 0)
                            putJsonArray("options") { add(kotlinx.serialization.json.JsonPrimitive("x")) }
                        })
                    }
                })
                add(buildJsonObject {
                    put("id", "calendar-type"); put("name", "Calendar Only"); put("type", "calendar-videos")
                    putJsonArray("extra") { add(buildJsonObject { put("name", "calendarVideosIds"); put("isRequired", true) }) }
                })
                add(buildJsonObject {
                    put("id", "aiom.similar"); put("name", "Similar"); put("type", "aiom.similar")
                    putJsonArray("extra") { add(buildJsonObject { put("name", "similar"); put("isRequired", true) }) }
                })
                add(buildJsonObject {
                    put("id", "search.anime.series"); put("name", "Search Anime Series"); put("type", "anime.series")
                    putJsonArray("extra") { add(buildJsonObject { put("name", "search"); put("isRequired", true) }) }
                })
                add(buildJsonObject {
                    put("id", "search.anime.movie"); put("name", "Search Anime Movies"); put("type", "anime.movie")
                    putJsonArray("extra") { add(buildJsonObject { put("name", "search"); put("isRequired", true) }) }
                })
                add(buildJsonObject {
                    put("id", "search.collection"); put("name", "Search Collections"); put("type", "collection")
                    putJsonArray("extra") { add(buildJsonObject { put("name", "search"); put("isRequired", true) }) }
                })
                repeat(8) { index ->
                    add(buildJsonObject {
                        put("id", "search.tail.$index"); put("name", "Tail Search $index"); put("type", "movie")
                        putJsonArray("extra") { add(buildJsonObject { put("name", "search"); put("isRequired", true) }) }
                    })
                }
            }
        }
        assertTrue((manifest["catalogs"] as kotlinx.serialization.json.JsonArray).size >= 78)

        val requests = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            requests += path
            val body = when {
                path.endsWith("/manifest.json") -> manifest.toString()
                path.contains("/catalog/anime/") -> """{"metas":[{"id":"kitsu:42","type":"series","name":"Frieren"}]}"""
                else -> """{"metas":[]}"""
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val directory = Files.createTempDirectory("viptv-local-aiometadata-")
        val secrets = object : SecretStore {
            private val values = mutableMapOf<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val local = NativeLocalConnection(directory.resolve("local.sqlite").toString(), secrets, client)
        val controller = ApplicationController(this)
        try {
            val installed = local.installAddon("default", "https://aiom.example/manifest.json")
            val addon = installed.single()
            assertTrue(Capability.SEARCH in addon.capabilities)

            val movieProbe = local.discoveryControls("default", "movie")
            assertEquals(listOf("movie", "series", "anime"), movieProbe.availableTypes())
            assertEquals("Available", movieProbe.search.availability)

            val animeControls = local.discoveryControls("default", "anime")
            assertEquals(listOf("movie", "series", "anime"), animeControls.availableTypes())
            assertEquals(listOf("anime.popular", "anime.genres", "anime.seasonal"), animeControls.catalogs.map { it.id })
            assertTrue(animeControls.catalogs.first().controls.none { it.id == "search" })

            val seriesControls = local.discoveryControls("default", "series")
            assertTrue(seriesControls.catalogs.none { it.id == "calendar-videos" })

            val popularPage = local.browse("default", BrowseQuery("anime", "anime.popular", addon.id))
            assertEquals(listOf("Frieren"), popularPage.cards.map { it.title })

            val genrePage = local.browse("default", BrowseQuery("anime", "anime.genres", addon.id, genre = "Action"))
            assertEquals(listOf("Frieren"), genrePage.cards.map { it.title })
            assertTrue(requests.any { it.contains("/catalog/anime/anime.genres/") && it.contains("genre=Action") })

            controller.local = local
            controller.accept(local.bootstrap("default"))
            withTimeout(5_000) { while (controller.state.value.discoveryMediaTypes == null) delay(10) }
            assertEquals(listOf("movie", "series", "anime"), controller.state.value.discoveryMediaTypes)
            assertTrue(controller.state.value.animeAvailable)

            controller.navigate(Screen.Anime)
            controller.job?.join()
            assertNull(controller.state.value.error, "Unexpected local anime browse error: ${controller.state.value.error}")
            assertEquals(Screen.Anime, controller.state.value.screen)
            assertEquals("anime", controller.state.value.browseQuery.type)
            assertEquals(listOf("Frieren"), controller.state.value.browseCards.map { it.title })
        } finally {
            controller.disconnect()
            local.close()
            directory.toFile().deleteRecursively()
        }
    }
}
