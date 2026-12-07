package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.forCatalog
import org.viptv.app.connection.missingRequired
import org.viptv.app.connection.selections
import org.viptv.app.connection.selectionKey
import org.viptv.app.connection.withDefaultCatalog
import org.viptv.app.connection.withRequiredDefaults
import org.viptv.app.features.browse.BrowserBrowseScreen
import org.viptv.app.features.browse.appliedFacets
import org.viptv.app.features.browse.browseFacets
import org.viptv.app.features.browse.clearedFilters
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.loadBrowse
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.QueryValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class BrowseRequiredFilterTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val requiredGenre = QueryControl(
        id = "genre",
        label = "genre",
        kind = ControlKind.SINGLECHOICE,
        required = true,
        choices = listOf(
            Choice("", "Any"),
            Choice("any", "Any"),
            Choice("Action", "Action"),
            Choice("Comedy", "Comedy"),
            Choice("Drama", "Drama"),
        ),
    )

    private val optionalGenre = QueryControl(
        id = "genre",
        label = "genre",
        kind = ControlKind.SINGLECHOICE,
        required = false,
        choices = listOf(
            Choice("Action", "Action"),
            Choice("Comedy", "Comedy"),
            Choice("Anime", "Anime"),
        ),
    )

    private val optionalYear = QueryControl(
        id = "year",
        label = "Year",
        kind = ControlKind.SINGLECHOICE,
        required = false,
        choices = listOf(Choice("2025", "2025"), Choice("2024", "2024")),
    )

    private val popularCatalog = DiscoveryCatalog(
        id = "popular",
        name = "Popular",
        type = "movie",
        connection_id = "addon:1",
        addon_id = 1,
        controls = listOf(optionalGenre, optionalYear),
        connection_name = "Cinemeta",
    )

    private val newMoviesCatalog = DiscoveryCatalog(
        id = "new",
        name = "New Movies",
        type = "movie",
        connection_id = "addon:1",
        addon_id = 1,
        controls = listOf(requiredGenre, optionalYear),
        connection_name = "Cinemeta",
    )

    private val requiredTextCatalog = DiscoveryCatalog(
        id = "search",
        name = "Search",
        type = "movie",
        connection_id = "addon:1",
        addon_id = 1,
        controls = listOf(QueryControl("search", "Search", ControlKind.TEXT, true, emptyList())),
        connection_name = "Cinemeta",
    )

    private val emptyChoicesCatalog = DiscoveryCatalog(
        id = "broken",
        name = "Broken",
        type = "movie",
        connection_id = "addon:1",
        addon_id = 1,
        controls = listOf(QueryControl("genre", "genre", ControlKind.SINGLECHOICE, true, listOf(Choice("", "Any")))),
        connection_name = "Cinemeta",
    )

    private val multiChoiceCatalog = DiscoveryCatalog(
        id = "multi",
        name = "Multi Genre",
        type = "movie",
        connection_id = "addon:1",
        addon_id = 1,
        controls = listOf(
            QueryControl(
                id = "genre",
                label = "Genre",
                kind = ControlKind.MULTICHOICE,
                required = true,
                choices = listOf(Choice("Sci-Fi", "Sci-Fi"), Choice("Horror", "Horror")),
                maximum_selections = 2,
            ),
            QueryControl("free", "Free only", ControlKind.TOGGLE, true, emptyList()),
        ),
        connection_name = "Cinemeta",
    )

    private fun controls(vararg catalogs: DiscoveryCatalog) = DiscoveryControls(
        provider_id = "stremio",
        media_types = listOf("movie"),
        controls = emptyList(),
        catalogs = catalogs.toList(),
        discovery = FeatureAvailability("Available"),
        search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"),
        calendar = FeatureAvailability("Unsupported"),
    )

    private fun store() = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun pageJson(id: String, title: String) = Json.encodeToString(
        CatalogPage(
            cards = listOf(Card(MediaIdentity(id = id, kind = "movie", ids = emptyList()), provider_id = "stremio", title = title, badges = emptyList())),
            complete = true,
        )
    )

    @Test fun switchingCatalogAutoFillsRequiredChoiceAndPreservesValidSelection() {
        val fromUnfiltered = BrowseQuery("movie", popularCatalog.id, popularCatalog.connection_id, extras = mapOf("year" to "2025"))
            .forCatalog(newMoviesCatalog)
        assertEquals("new", fromUnfiltered.catalog)
        assertEquals("Action", fromUnfiltered.genre)
        assertTrue(fromUnfiltered.extras.isEmpty())

        val fromValidGenre = BrowseQuery("movie", popularCatalog.id, popularCatalog.connection_id, genre = "Comedy", extras = mapOf("year" to "2025"))
            .forCatalog(newMoviesCatalog)
        assertEquals("Comedy", fromValidGenre.genre)
        assertTrue(fromValidGenre.extras.isEmpty())

        val fromInvalidGenre = BrowseQuery("movie", popularCatalog.id, popularCatalog.connection_id, genre = "Anime")
            .forCatalog(newMoviesCatalog)
        assertEquals("Action", fromInvalidGenre.genre)

        val multi = BrowseQuery("movie", popularCatalog.id, popularCatalog.connection_id).forCatalog(multiChoiceCatalog)
        assertEquals(listOf("Sci-Fi"), multi.selections("genre"))
        assertEquals(listOf("true"), multi.selections("free"))

        val paged = BrowseQuery("movie", newMoviesCatalog.id, newMoviesCatalog.connection_id, skip = 40, genre = "Comedy", cursor = "c40")
        assertEquals(paged, paged.withRequiredDefaults(newMoviesCatalog))
    }

    @Test fun switchingToRequiredCatalogInControllerAutoFillsAndLoadsCards() = runBlocking {
        val discoverQueries = EngineRequests<Map<String, String>>()
        val available = controls(popularCatalog, newMoviesCatalog)
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/discovery-controls" -> respond(
                    Json.encodeToString(available),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "/api/discover" -> {
                    discoverQueries += request.url.parameters.entries().associate { it.key to it.value.joinToString(",") }
                    respond(
                        pageJson("tt1", "New Action Movie"),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store(), client, browserMode = false)
        val controller = ApplicationController(this, store())
        controller.connection = remote
        controller.mutable.value = ApplicationState(
            screen = Screen.Movies,
            selectedProfile = "owner",
            browseControls = available,
            browseQuery = BrowseQuery("movie", popularCatalog.id, popularCatalog.connection_id),
        )
        try {
            val switched = controller.state.value.browseQuery.forCatalog(newMoviesCatalog)
            controller.loadBrowse(switched)
            assertNull(controller.state.value.error)
            assertEquals("new", controller.state.value.browseQuery.catalog)
            assertEquals("Action", controller.state.value.browseQuery.genre)
            assertEquals(listOf("New Action Movie"), controller.state.value.browseCards.map { it.title })
            assertEquals("Action", discoverQueries.single()["genre"])
            assertEquals("new", discoverQueries.single()["catalog"])
        } finally {
            remote.close()
        }
    }

    @Test fun openingTypeWhoseOnlyCatalogRequiresChoiceAutoFillsAndLoads() = runBlocking {
        val discoverQueries = EngineRequests<Map<String, String>>()
        val available = controls(newMoviesCatalog)
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/discovery-controls" -> respond(
                    Json.encodeToString(available),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "/api/discover" -> {
                    discoverQueries += request.url.parameters.entries().associate { it.key to it.value.joinToString(",") }
                    respond(
                        pageJson("tt2", "Opening Movie"),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store(), client, browserMode = false)
        val controller = ApplicationController(this, store())
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Movies, selectedProfile = "owner")
        try {
            controller.loadBrowse(BrowseQuery("movie"))
            assertNull(controller.state.value.error)
            assertEquals("new", controller.state.value.browseQuery.catalog)
            assertEquals("Action", controller.state.value.browseQuery.genre)
            assertEquals(listOf("Opening Movie"), controller.state.value.browseCards.map { it.title })
            assertEquals("Action", discoverQueries.single()["genre"])
        } finally {
            remote.close()
        }
    }

    @Test fun clearingFiltersResetsOptionalFiltersAndKeepsRequiredDefaultWithoutError() = runBlocking {
        val discoverQueries = EngineRequests<Map<String, String>>()
        val available = controls(newMoviesCatalog)
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/discovery-controls" -> respond(
                    Json.encodeToString(available),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "/api/discover" -> {
                    discoverQueries += request.url.parameters.entries().associate { it.key to it.value.joinToString(",") }
                    respond(
                        pageJson("tt3", "Default Action"),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store(), client, browserMode = false)
        val controller = ApplicationController(this, store())
        controller.connection = remote
        controller.mutable.value = ApplicationState(
            screen = Screen.Movies,
            selectedProfile = "owner",
            browseControls = available,
            browseQuery = BrowseQuery("movie", newMoviesCatalog.id, newMoviesCatalog.connection_id, genre = "Comedy", extras = mapOf("year" to "2024")),
        )
        try {
            val cleared = clearedFilters(controller.state.value.browseQuery, newMoviesCatalog)
            assertEquals("Action", cleared.genre)
            assertTrue(cleared.extras.isEmpty())
            controller.loadBrowse(cleared)
            assertNull(controller.state.value.error)
            assertEquals("Action", controller.state.value.browseQuery.genre)
            assertTrue(controller.state.value.browseQuery.extras.isEmpty())
            assertEquals(listOf("Default Action"), controller.state.value.browseCards.map { it.title })
            assertEquals("Action", discoverQueries.single()["genre"])
            assertNull(discoverQueries.single()["extras"])

            controller.loadBrowse(clearedFilters(controller.state.value.browseQuery))
            assertNull(controller.state.value.error)
            assertEquals("Action", controller.state.value.browseQuery.genre)
        } finally {
            remote.close()
        }
    }

    @Test fun requiredControlsWithoutSelectableChoicesStillSurfaceMissingRequiredError() = runBlocking {
        var discoverCalls = 0
        val available = controls(requiredTextCatalog, emptyChoicesCatalog)
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/discovery-controls" -> respond(
                    Json.encodeToString(available),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "/api/discover" -> {
                    discoverCalls++
                    respond("""{"cards":[],"complete":true}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store(), client, browserMode = false)
        val controller = ApplicationController(this, store())
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Movies, selectedProfile = "owner", browseControls = available)
        try {
            controller.loadBrowse(BrowseQuery("movie", requiredTextCatalog.id, requiredTextCatalog.connection_id))
            assertEquals("Choose the required filters: Search.", controller.state.value.error)

            controller.loadBrowse(BrowseQuery("movie", emptyChoicesCatalog.id, emptyChoicesCatalog.connection_id, genre = "Stale"))
            assertEquals("Choose the required filters: genre.", controller.state.value.error)
            assertNull(controller.state.value.browseQuery.genre)
            assertEquals(0, discoverCalls)
        } finally {
            remote.close()
        }
    }

    @Test fun filterBarHidesClearAtRequiredDefaultAndRestoresDefaultOnClear() {
        val available = controls(popularCatalog, newMoviesCatalog)
        val posters = PreviewData.posters.map { it.copy(poster = null) }
        var query by mutableStateOf(BrowseQuery("movie").withDefaultCatalog(available))

        var frame = 0L
        val scene = ImageComposeScene(1440, 900, Density(1f)) {
            ViptvTheme(false, pointer = true) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    BrowserBrowseScreen(
                        screen = Screen.Movies,
                        cards = posters,
                        controls = available,
                        query = query,
                        busy = false,
                        error = null,
                        more = null,
                        open = {},
                        changed = { id, value ->
                            query = when (id) {
                                "genre" -> query.copy(genre = value.takeIf(String::isNotBlank), values = emptyList())
                                else -> query.copy(extras = if (value.isBlank()) query.extras - id else query.extras + (id to value))
                            }.withRequiredDefaults(available)
                        },
                        multipleChanged = { id, values ->
                            query = query.copy(values = listOf(QueryValue(id, values))).withRequiredDefaults(available)
                        },
                        applyQuery = { query = it.withRequiredDefaults(available) },
                    )
                }
            }
        }
        try {
            fun render(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
            fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
            fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
            fun has(label: String) = nodes().any { text(it) == label }
            fun triggers() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList }
                .sortedBy { it.boundsInRoot.left }.map(::text)
            fun open(label: String) {
                nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && text(it) == label }
                    .config[SemanticsActions.OnClick].action!!.invoke()
                render()
            }
            fun pick(label: String) {
                nodes().single {
                    it.config.getOrNull(SemanticsProperties.Role) in listOf(Role.RadioButton, Role.Checkbox) &&
                        it.config.getOrNull(SemanticsProperties.Text).orEmpty().first().text == label
                }.config[SemanticsActions.OnClick].action!!.invoke()
                render()
            }
            fun press(label: String) {
                nodes().first { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
                    .config[SemanticsActions.OnClick].action!!.invoke()
                render()
            }

            render()
            open("Catalog: Popular Movies")
            pick("New Movies")
            assertEquals("new", query.catalog)
            assertEquals("Action", query.genre)
            assertTrue("genre: Action" in triggers())
            assertFalse("genre: Required" in triggers())
            assertFalse(has("Clear"))

            open("genre: Action")
            pick("Comedy")
            open("Year: Any")
            pick("2024")
            assertTrue(has("Clear"))

            press("Clear")
            assertEquals("new", query.catalog)
            assertEquals("Action", query.genre)
            assertTrue(query.extras.isEmpty())
            assertTrue("genre: Action" in triggers())
            assertFalse(has("Clear"))
            assertEquals(emptyList(), available.missingRequired(query))
            assertEquals(emptyList(), appliedFacets(browseFacets(available, query, showType = false), query))
        } finally {
            scene.close()
        }
    }
}
