package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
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
import org.junit.Rule
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.withDefaultCatalog
import org.viptv.app.connection.withSelections
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.browse.BrowserBrowseScreen
import org.viptv.app.features.browse.browseFacets
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.QueryControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class DiscoverFilterBarTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val posters = PreviewData.posters.map { it.copy(poster = null) }
    private val genre = QueryControl(
        "genre", "Genre", ControlKind.SINGLECHOICE, false,
        listOf(Choice("action", "Action"), Choice("comedy", "Comedy"), Choice("drama", "Drama")),
    )
    private val textGenre = QueryControl("genre", "Genre", ControlKind.TEXT, false, emptyList())
    private val sort = QueryControl(
        "sort", "Sort", ControlKind.SINGLECHOICE, true,
        listOf(Choice("popular", "Popular"), Choice("new", "New")),
    )
    private val languages = QueryControl(
        "language", "Languages", ControlKind.MULTICHOICE, false,
        listOf(Choice("en", "English"), Choice("ja", "Japanese")), maximum_selections = 2,
    )
    private val free = QueryControl("free", "Free only", ControlKind.TOGGLE, false, emptyList())
    private val search = QueryControl("search", "Search", ControlKind.TEXT, false, emptyList())
    private val noteText = QueryControl("note", "Keyword", ControlKind.TEXT, false, emptyList())

    private val popular = DiscoveryCatalog(
        "top", "Popular", "movie", "c1",
        controls = listOf(sort, genre, languages, free, search, noteText),
        connection_name = "Cinemeta",
    )
    private val featured = DiscoveryCatalog(
        "featured", "Featured", "movie", "c2",
        controls = listOf(search, textGenre),
        connection_name = "TMDB",
    )
    private val seriesPopular = DiscoveryCatalog(
        "top", "Popular", "series", "c1",
        controls = listOf(genre, search),
        connection_name = "Cinemeta",
    )

    private fun controls(
        topControls: List<QueryControl> = emptyList(),
        mediaTypes: List<String> = listOf("movie", "series"),
        catalogs: List<DiscoveryCatalog> = listOf(popular, featured, seriesPopular),
    ) = DiscoveryControls(
        provider_id = "stremio",
        media_types = mediaTypes,
        controls = topControls,
        catalogs = catalogs,
        discovery = FeatureAvailability("Available"),
        search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"),
        calendar = FeatureAvailability("Unsupported"),
    )

    @Test fun browseFacetsForDiscoverAlwaysIncludesTypeAndOnlyChoiceGenreWithoutSearchOrExtras() {
        val noTopType = controls(topControls = emptyList(), mediaTypes = listOf("movie", "series", "anime"))
        val facets = browseFacets(noTopType, BrowseQuery("movie", "top", "c1"), showType = true)
        assertEquals(listOf("type", "genre"), facets.map { it.id })
        assertEquals(listOf("movie", "series", "anime"), facets.first().choices.map { it.value })
        assertEquals(listOf("Movies", "Series", "Anime"), facets.first().choices.map { it.label })

        val featuredFacets = browseFacets(noTopType, BrowseQuery("movie", "featured", "c2"), showType = true)
        assertEquals(listOf("type"), featuredFacets.map { it.id }, "text-kind genre and search are excluded, Type remains")

        val serverType = QueryControl(
            "type", "Type", ControlKind.SINGLECHOICE, false,
            listOf(Choice("movie", "Movies"), Choice("series", "TV Shows")),
        )
        val withServerType = controls(topControls = listOf(serverType, search, sort), mediaTypes = listOf("movie", "series"))
        val merged = browseFacets(withServerType, BrowseQuery("movie", "top", "c1"), showType = true)
        assertEquals(listOf("type", "genre"), merged.map { it.id })
        assertEquals(listOf("Movies", "TV Shows"), merged.first().choices.map { it.label })
    }

    @Test fun withDefaultCatalogSkipsRequiredTextCatalogWhenChoiceCatalogExists() {
        val searchOnly = DiscoveryCatalog(
            "search", "Search", "movie", "c1",
            controls = listOf(QueryControl("search", "Search", ControlKind.TEXT, true, emptyList())),
            connection_name = "Cinemeta",
        )
        val requiredGenre = DiscoveryCatalog(
            "genres", "By Genre", "movie", "c1",
            controls = listOf(genre.copy(required = true)),
            connection_name = "Cinemeta",
        )
        val query = BrowseQuery("movie").withDefaultCatalog(controls(catalogs = listOf(searchOnly, requiredGenre)))
        assertEquals("genres", query.catalog)
        assertEquals("action", query.genre)
    }

    @Test fun desktopDiscoverShowsOnlyTypeCatalogGenreAndKeepsTypeWhenSwitchingCatalogs() {
        val available = controls(topControls = emptyList(), mediaTypes = listOf("movie", "series"))
        var query by mutableStateOf(BrowseQuery("movie", "top", "c1"))
        val requests = mutableListOf<String>()

        Page(1440, 900, pointer = true) {
            BrowseScreen(
                screen = Screen.Discover,
                home = null,
                television = false,
                open = {},
                loadedCards = posters,
                controls = available,
                query = query,
                filterChanged = { id, value ->
                    requests += "$id=$value"
                    query = if (id == "type") BrowseQuery(value).withDefaultCatalog(available)
                    else query.withSelections(id, listOf(value).filter(String::isNotBlank))
                },
                multipleChanged = { id, values ->
                    requests += "$id=${values.joinToString(",")}"
                    query = query.withSelections(id, values)
                },
                applyQuery = { query = it },
            )
        }.use { page ->
            assertEquals(listOf("Type: Movies", "Catalog: Popular Movies", "Genre: Any"), page.triggers())
            assertFalse(page.has("Search: Any") || page.has("Sort: Popular") || page.has("Sort: Required") ||
                page.has("Languages: Any") || page.has("Free only") || page.has("Keyword: Any"))

            page.open("Catalog: Popular Movies")
            page.pick("Featured Movies")
            assertEquals(listOf("Type: Movies", "Catalog: Featured Movies"), page.triggers(),
                "Type stays visible after switching to a catalog without choice genres")

            page.open("Type: Movies")
            assertEquals(listOf("Movies", "Series"), page.options())
            page.pick("Series")
            assertEquals("type=series", requests.last())
            assertEquals(listOf("Type: Series", "Catalog: Popular Series", "Genre: Any"), page.triggers())
        }
    }

    @Test fun browserAndTvDiscoverShowOnlyThreeDropdownsWithNoSearch() {
        val available = controls(topControls = listOf(search, sort), mediaTypes = listOf("movie", "series"))
        var query by mutableStateOf(BrowseQuery("movie", "top", "c1"))

        Page(1440, 900, pointer = true) {
            BrowserBrowseScreen(
                screen = Screen.Discover,
                cards = posters,
                controls = available,
                query = query,
                busy = false,
                error = null,
                more = null,
                open = {},
                changed = { id, value ->
                    query = if (id == "type") BrowseQuery(value).withDefaultCatalog(available)
                    else query.withSelections(id, listOf(value).filter(String::isNotBlank))
                },
                multipleChanged = { id, values -> query = query.withSelections(id, values) },
                applyQuery = { query = it },
            )
        }.use { page ->
            assertEquals(listOf("Type: Movies", "Catalog: Popular Movies", "Genre: Any"), page.triggers())
            assertFalse(page.has("Search: Any") || page.has("Sort: Required") || page.has("Free only"))
        }

        Page(1920, 1080, pointer = false, television = true) {
            BrowseScreen(
                screen = Screen.Discover,
                home = null,
                television = true,
                open = {},
                loadedCards = posters,
                controls = available,
                query = BrowseQuery("movie", "top", "c1"),
            )
        }.use { page ->
            assertEquals(listOf("Type: Movies", "Catalog: Popular Movies", "Genre: Any"), page.triggers())
            assertFalse(page.has("Search: Any") || page.has("Sort: Required") || page.has("Free only"))
        }
    }

    private class Page(
        width: Int,
        height: Int,
        pointer: Boolean,
        television: Boolean = false,
        content: @Composable () -> Unit,
    ) : AutoCloseable {
        private var frame = 0L
        val scene = ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(television, pointer = pointer) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }.also { s -> repeat(20) { s.render(frame++ * 16_666_667L).close() } }

        private fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun has(label: String) = nodes().any { text(it) == label }
        fun triggers() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList }
            .sortedBy { it.boundsInRoot.left }.map(::text)
        private fun rows() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) in listOf(Role.RadioButton, Role.Checkbox) }
            .sortedBy { it.boundsInRoot.top }
        private fun label(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().first().text.removeSuffix(" · unavailable")
        fun options() = rows().map(::label)
        fun open(label: String) {
            nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && text(it) == label }
                .config[SemanticsActions.OnClick].action!!.invoke()
            frames()
        }
        fun pick(label: String) {
            rows().single { label(it) == label }.config[SemanticsActions.OnClick].action!!.invoke()
            frames()
        }
        override fun close() = scene.close()
    }
}
