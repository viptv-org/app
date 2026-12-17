package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.MediaIdentity
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class GroupedSearchUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    @Test fun suppliedCarouselTitleRemainsVisibleForOneRowAndLaterProviderResultsKeepTheirOwnActions() {
        val first = Card(MediaIdentity("same-id", "movie", emptyList()), provider_id = "stremio", title = "First copy", badges = emptyList())
        val second = first.copy(title = "Second copy")
        val firstRow = SearchResultRow("addon:1", "First provider", "stremio", addon_id = 1, cards = listOf(first))
        val rows = mutableStateOf(listOf(firstRow))
        var opened: Card? = null
        val scene = ImageComposeScene(1440, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("same", emptyList(), emptyList(), false, null, true, {}, { opened = it },
                        editQuery = {}, searchRows = rows.value)
                }
            }
        }
        try {
            frames(scene, 0)
            assertTrue(nodes(scene).any { text(it).contains("First provider") }, "A single supplied row must keep its carousel title")
            rows.value = listOf(firstRow,
                SearchResultRow("addon:2", "Second provider", "stremio", addon_id = 2, cards = listOf(second)),
                SearchResultRow("addon:3", "Unavailable provider", "stremio", addon_id = 3, state = "Failed", message = "private upstream sentinel"))
            frames(scene, 20)
            val nodes = nodes(scene)
            assertTrue(nodes.any { text(it).contains("First copy") })
            assertTrue(nodes.any { text(it).contains("Second copy") })
            assertTrue(nodes.any { text(it).contains("This search provider could not respond") })
            assertFalse(nodes.any { text(it).contains("private upstream sentinel") })
            val choice = nodes.single { it.config.contains(SemanticsActions.OnClick) && text(it).contains("Second copy") }
            assertTrue(choice.config[SemanticsActions.OnClick].action!!.invoke())
            assertSame(second, opened)
        } finally { scene.close() }
    }

    @Test fun channelsScopeWithNoChannelMatchShowsTheChannelsEmptyState() {
        val movie = Card(MediaIdentity("only-title", "movie", emptyList()), provider_id = "stremio", title = "Only copy", badges = emptyList())
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("spider", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, filters = setOf("Channels"),
                        searchRows = listOf(SearchResultRow("addon:1", "First provider", "stremio", addon_id = 1, cards = listOf(movie))))
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertEquals(1, texts.count { it == "No channels match your search." })
            assertFalse(texts.any { it == "No matching titles" })
            assertFalse(texts.any { it == "First provider" })
            assertFalse(texts.any { it == "Only copy" })
        } finally { scene.close() }
    }

    @Test fun titleScopeWithNoMatchKeepsTheTitleEmptyStateCopy() {
        val channel = Card(MediaIdentity("only-channel", "channel", emptyList()), provider_id = "stremio", title = "Only channel", badges = emptyList())
        val scene = ImageComposeScene(1440, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("spider", emptyList(), emptyList(), false, null, true, {}, {},
                        editQuery = {}, filters = setOf("Movies"),
                        searchRows = listOf(SearchResultRow("addon:1", "First provider", "stremio", addon_id = 1, cards = listOf(channel))))
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertEquals(1, texts.count { it == "No matching titles" })
            assertFalse(texts.any { it == "No channels match your search." })
        } finally { scene.close() }
    }

    @Test fun anEmptySearchShowsTheDesignEmptyStateCopy() {
        val scene = ImageComposeScene(1440, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("spider", emptyList(), emptyList(), false, null, true, {}, {}, editQuery = {})
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertEquals(1, texts.count { it == "No matching titles" })
            assertFalse(texts.any { it.contains("No matches") })
        } finally { scene.close() }
    }

    @Test fun failedProviderBlocksSitBelowTheProvidersThatReturnedResults() {
        val result = Card(MediaIdentity("result-id", "movie", emptyList()), provider_id = "addon:1", title = "Returned title", badges = emptyList())
        val rows = listOf(
            SearchResultRow("simkl:anime", "Anime", "simkl", state = "Failed"),
            SearchResultRow("simkl:movie", "Movies", "simkl", state = "Failed"),
            SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(result)),
            SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed"))
        val scene = ImageComposeScene(600, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("dune", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows)
                }
            }
        }
        try {
            frames(scene, 0)
            val nodes = nodes(scene)
            val resultTop = nodes.filter { text(it).contains("Returned title") }.minOf { it.boundsInRoot.top }
            val failedTops = nodes.filter { text(it).contains("This search provider could not respond") }.map { it.boundsInRoot.top }
            assertEquals(3, failedTops.size)
            assertTrue(failedTops.all { it > resultTop }, "Failed provider blocks must render below the providers that returned results")
        } finally { scene.close() }
    }

    @Test fun aFailedSearchOffersTheRetryThatIssuesTheSameQueryAgain() {
        var retried = 0
        val scene = ImageComposeScene(600, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("dune", emptyList(), emptyList(), false, "Your server took too long to answer this search. Try again.", false, {}, {},
                        editQuery = {}, retry = { retried++ })
                }
            }
        }
        try {
            frames(scene, 0)
            val nodes = nodes(scene)
            assertTrue(nodes.any { text(it).contains("took too long") })
            val retry = nodes.single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Try again" }
            assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, retried)
        } finally { scene.close() }
    }

    @Test fun aQueryWhereEveryProviderFailedShowsOneFailureLineAndNoProviderBlocks() {
        val rows = listOf("Movies Search", "Series Search", "People Search Movies", "People Search Series")
            .map { SearchResultRow(it.lowercase().replace(' ', '-'), it, "stremio", state = "Failed") }
        val scene = ImageComposeScene(600, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("zzzqx", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows)
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertEquals(1, texts.count { it == "This search provider could not respond. Try again." })
            assertFalse(texts.any { it == "Movies Search" || it == "People Search Series" })
            assertFalse(texts.any { it == "No matching titles" })
        } finally { scene.close() }
    }

    @Test fun providersThatOnlyCameBackEmptyStillSayNoMatchingTitles() {
        val rows = listOf(SearchResultRow("addon:1", "First provider", "stremio", addon_id = 1, state = "Empty"),
            SearchResultRow("addon:2", "Second provider", "stremio", addon_id = 2, state = "Empty"))
        val scene = ImageComposeScene(600, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("zzzqx", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows)
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertEquals(1, texts.count { it == "No matching titles" })
            assertFalse(texts.any { it == "First provider" })
        } finally { scene.close() }
    }

    @Test fun aProviderThatNeedsCredentialsShowsTheEmptyStateNotAPerProviderBlock() {
        val rows = listOf(
            SearchResultRow("movies-search", "Movies Search", "stremio", state = "Empty"),
            SearchResultRow("tv-shows", "TV Shows", "stremio", state = "Failed",
                message = "This add-on needs valid credentials to search."))
        val scene = ImageComposeScene(600, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("zzzqx", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows)
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertEquals(1, texts.count { it == "No matching titles" })
            assertFalse(texts.any { it == "TV Shows" })
            assertFalse(texts.any { it.contains("could not respond") })
        } finally { scene.close() }
    }

    @Test fun oneGenuineFailureAmongWorkingProvidersShowsOnlyThatGroupsError() {
        val result = Card(MediaIdentity("result-id", "movie", emptyList()), provider_id = "addon:1", title = "Returned title", badges = emptyList())
        val rows = listOf(
            SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(result)),
            SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed"))
        val scene = ImageComposeScene(600, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("dog", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows)
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertTrue(texts.any { it == "Returned title" })
            assertEquals(1, texts.count { it == "This search provider could not respond. Try again." })
            assertTrue(texts.any { it == "Cinemeta" })
            assertTrue(texts.any { it == "TV Shows" })
            assertFalse(texts.any { it == "No matching titles" })
        } finally { scene.close() }
    }

    @Test fun idleSearchShowsRecentAndTrendingSearches() {
        var queried: String? = null
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("", emptyList(), emptyList(), false, null, false, { queried = it }, {}, editQuery = {},
                        recentSearches = listOf("monster", "naruto"), trendingSearches = listOf("The Whisper Man", "Mayday"))
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertTrue(texts.contains("Recent"))
            assertTrue(texts.contains("monster"))
            assertTrue(texts.contains("naruto"))
            assertTrue(texts.contains("Trending searches"))
            assertTrue(texts.contains("The Whisper Man"))
            assertTrue(texts.contains("Mayday"))
            val recent = nodes(scene).single { it.config.contains(SemanticsActions.OnClick) && text(it) == "monster" }
            assertTrue(recent.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("monster", queried)
        } finally { scene.close() }
    }

    @Test fun idleDesktopSearchAlsoShowsRecentAndTrending() {
        val scene = ImageComposeScene(1440, 1100, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("", emptyList(), emptyList(), false, null, true, {}, {}, editQuery = {},
                        recentSearches = listOf("monster"), trendingSearches = listOf("Mayday"))
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertTrue(texts.contains("Recent"))
            assertTrue(texts.contains("monster"))
            assertTrue(texts.contains("Trending searches"))
            assertTrue(texts.contains("Mayday"))
        } finally { scene.close() }
    }

    @Test fun idleSearchRecentHeaderOffersClear() {
        var cleared = 0
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("", emptyList(), emptyList(), false, null, false, {}, {}, editQuery = {},
                        recentSearches = listOf("monster"), clearRecents = { cleared++ })
                }
            }
        }
        try {
            frames(scene, 0)
            val clear = nodes(scene).single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Clear" }
            assertTrue(clear.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, cleared)
        } finally { scene.close() }
    }

    @Test fun aFailedProviderShelfOffersTheRetryThatIssuesTheSameQueryAgain() {
        var retried = 0
        val result = Card(MediaIdentity("result-id", "movie", emptyList()), provider_id = "addon:1", title = "Returned title", badges = emptyList())
        val rows = listOf(
            SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(result)),
            SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed"))
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("dog", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows, retry = { retried++ })
                }
            }
        }
        try {
            frames(scene, 0)
            val texts = nodes(scene).map(::text)
            assertTrue(texts.any { it == "This search provider could not respond. Try again." })
            val retry = nodes(scene).single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Try again" }
            assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, retried)
        } finally { scene.close() }
    }

    @Test fun aQueryWhereEveryProviderFailedOffersTheRetryForTheSameQuery() {
        var retried = 0
        val rows = listOf("Movies Search", "Series Search")
            .map { SearchResultRow(it.lowercase().replace(' ', '-'), it, "stremio", state = "Failed") }
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("zzzqx", emptyList(), emptyList(), false, null, false, {}, {},
                        editQuery = {}, searchRows = rows, retry = { retried++ })
                }
            }
        }
        try {
            frames(scene, 0)
            assertEquals(1, nodes(scene).count { text(it) == "This search provider could not respond. Try again." })
            val retry = nodes(scene).single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Try again" }
            assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, retried)
        } finally { scene.close() }
    }

    @Test fun catalogSearchRowsDrawTypeAddonCatalogHeadingsAcrossDesktopWebAndPhone() {
        val movie = Card(MediaIdentity("sev-movie", "movie", emptyList()), provider_id = "addon:1", title = "Movie result", badges = emptyList())
        val series = Card(MediaIdentity("sev-series", "series", emptyList()), provider_id = "addon:1", title = "Series result", badges = emptyList())
        val aioMovie = Card(MediaIdentity("aio-movie", "movie", emptyList()), provider_id = "addon:2", title = "AIO movie", badges = emptyList())
        val iptvVod = Card(MediaIdentity("iptv-vod", "movie", emptyList()), provider_id = "iptv:1", title = "IPTV film", badges = emptyList())
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "account", name = "Cinemeta", enabled = true, revision = 1, capabilities = emptyList()),
            IntegrationConnection("addon:2", "stremio", "account", name = "AIOMetadata", enabled = true, revision = 1, capabilities = emptyList()),
            IntegrationConnection("iptv:1", "iptv", "account", name = "My IPTV", enabled = true, revision = 1, capabilities = emptyList()),
        )
        val rows = listOf(
            SearchResultRow("addon:1:movie:popular", "Popular Movies", "stremio", addon_id = 1, cards = listOf(movie)),
            SearchResultRow("addon:1:series:popular", "Popular Series", "stremio", addon_id = 1, cards = listOf(series)),
            SearchResultRow("addon:2:movie:movies-search", "Movies Search", "stremio", addon_id = 2, cards = listOf(aioMovie)),
            SearchResultRow("iptv:1:vod:action", "Action VOD", "iptv:1", cards = listOf(iptvVod)),
        )
        for ((label, width, desktop, browser) in listOf(
            Quad("desktop", 1440, true, false),
            Quad("web", 1440, false, true),
            Quad("phone", 390, false, false),
        )) {
            val scene = ImageComposeScene(width, 1600, Density(1f)) {
                ViptvTheme(pointer = desktop || browser) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        SearchScreen("sev", emptyList(), addons, false, null, desktop, {}, {},
                            editQuery = {}, searchRows = rows, browser = browser)
                    }
                }
            }
            try {
                frames(scene, 0)
                val texts = nodes(scene).map(::text)
                assertTrue(texts.any { it == "Movie - Cinemeta: Popular" }, "$label: Cinemeta movie heading: $texts")
                assertTrue(texts.any { it == "Series - Cinemeta: Popular" }, "$label: Cinemeta series heading: $texts")
                assertTrue(texts.any { it == "Movie - AIOMetadata: Movies Search" }, "$label: AIOMetadata heading: $texts")
                assertTrue(texts.any { it == "VOD - My IPTV: Action" }, "$label: IPTV VOD heading: $texts")
                assertFalse(texts.any { it == "Popular Movies" }, "$label: raw catalog title is formatted")
            } finally { scene.close() }
        }
    }

    @Test fun desktopAndWebAlwaysRenderHorizontalPosterCarouselsInsteadOfFlatGrid() {
        val cards = (1..12).map { index ->
            Card(MediaIdentity("m-$index", "movie", emptyList()), provider_id = "addon:1", title = "Dune $index", badges = emptyList())
        }
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "account", name = "Cinemeta", enabled = true, revision = 1, capabilities = emptyList()),
        )
        for ((label, desktop, browser) in listOf(Triple("desktop", true, false), Triple("web", false, true))) {
            val scene = ImageComposeScene(1440, 900, Density(1f)) {
                ViptvTheme(pointer = true) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        SearchScreen("dune", cards, addons, false, null, desktop, {}, {},
                            editQuery = {}, browser = browser)
                    }
                }
            }
            try {
                frames(scene, 0)
                val all = nodes(scene)
                val first = all.single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Dune 1" }
                val second = all.single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Dune 2" }
                assertEquals(first.boundsInRoot.top, second.boundsInRoot.top, 1f, "$label: poster cards sit in one horizontal row")
                assertTrue(second.boundsInRoot.left > first.boundsInRoot.right, "$label: second card sits to the right of the first")
                val row = all.filter { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }
                    .singleOrNull { strip -> flatten(strip).any { it.id == first.id } }
                assertNotNull(row, "$label: results live in a horizontal LazyRow carousel, not a flat grid")
                assertTrue(all.any { text(it) == "Cinemeta" }, "$label: single-provider carousel keeps its section header")
                val next = all.single { it.config.contains(SemanticsActions.OnClick) && description(it).contains("Next items") }
                assertFalse(next.config.contains(SemanticsProperties.Disabled), "$label: carousel Next button is enabled for 12 cards")
                assertTrue(next.config[SemanticsActions.OnClick].action!!.invoke(), "$label: carousel Next button clicks")
                frames(scene, 40)
                val after = nodes(scene)
                assertTrue(after.any { text(it) == "Dune 8" || text(it) == "Dune 9" }, "$label: Next button pages cards horizontally")
            } finally { scene.close() }
        }
    }

    @Test fun desktopCarouselsPreserveFilterChipsAndHeaderOrder() {
        val movie = Card(MediaIdentity("m1", "movie", emptyList()), provider_id = "addon:1", title = "Dune Movie", badges = emptyList())
        val series = Card(MediaIdentity("s1", "series", emptyList()), provider_id = "addon:1", title = "Dune Series", badges = emptyList())
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "account", name = "Cinemeta", enabled = true, revision = 1, capabilities = emptyList()),
        )
        val rows = listOf(
            SearchResultRow("addon:1:movie:popular", "Popular Movies", "stremio", addon_id = 1, cards = listOf(movie)),
            SearchResultRow("addon:1:series:popular", "Popular Series", "stremio", addon_id = 1, cards = listOf(series)),
        )
        val filters = mutableStateOf(emptySet<String>())
        val scene = ImageComposeScene(1440, 1000, Density(1f)) {
            ViptvTheme(pointer = true) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SearchScreen("dune", emptyList(), addons, false, null, true, {}, {},
                        editQuery = {}, searchRows = rows, filters = filters.value, filterChanged = { filters.value = it })
                }
            }
        }
        try {
            frames(scene, 0)
            val all = nodes(scene)
            val movieHeading = all.first { text(it) == "Movie - Cinemeta: Popular" }
            val seriesHeading = all.first { text(it) == "Series - Cinemeta: Popular" }
            assertTrue(seriesHeading.boundsInRoot.top > movieHeading.boundsInRoot.bottom, "carousels stack vertically in order")
            val seriesChip = all.single { it.config.contains(SemanticsActions.OnClick) && text(it) == "Series" }
            assertTrue(seriesChip.config[SemanticsActions.OnClick].action!!.invoke())
            frames(scene, 20)
            val filtered = nodes(scene).map(::text)
            assertTrue(filtered.any { it == "Series - Cinemeta: Popular" })
            assertTrue(filtered.any { it == "Dune Series" })
            assertFalse(filtered.any { it == "Movie - Cinemeta: Popular" })
            assertFalse(filtered.any { it == "Dune Movie" })
        } finally { scene.close() }
    }

    private data class Quad(val label: String, val width: Int, val desktop: Boolean, val browser: Boolean)

    private fun frames(scene: ImageComposeScene, start: Int) = repeat(20) {
        scene.render((start + it) * 16_666_667L).close()
    }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun description(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
}
