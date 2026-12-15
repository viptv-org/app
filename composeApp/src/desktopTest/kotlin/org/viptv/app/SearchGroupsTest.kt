package org.viptv.app

import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.search.*
import org.viptv.engine.wire.*
import kotlin.test.*

class SearchGroupsTest {
    private fun card(provider: String, kind: String = "movie") = Card(MediaIdentity("shared-title", kind, emptyList()), provider_id = provider,
        title = "Same title", badges = emptyList())

    @Test fun suppliedRowsKeepProviderProvenanceCategoryTitlesAndPartialFailures() {
        val common = card("stremio")
        val rows = listOf(SearchResultRow("anime", "Simkl Anime", "simkl", cards = listOf(card("simkl", "series").copy(category = "anime"))),
            SearchResultRow("addon:1", "First add-on", "stremio", addon_id = 1, cards = listOf(common)),
            SearchResultRow("addon:2", "Second add-on", "stremio", addon_id = 2, cards = listOf(common), message = "private partial failure"),
            SearchResultRow("addon:3", "Slow add-on", "stremio", addon_id = 3, state = "Failed", message = "private upstream address"))
        val groups = searchResultGroups(rows)
        assertEquals(rows.map { it.title }, groups.map { it.label })
        assertEquals(3, groups.sumOf { it.cards.size })
        assertEquals(common, groups[1].cards.single())
        assertEquals(common, groups[2].cards.single())
        assertNotEquals(searchFocusKey(groups[1], common), searchFocusKey(groups[2], common))
        assertEquals("Some search results are unavailable. Try again.", groups[2].message)
        assertFalse(groups.last().message.orEmpty().contains("private upstream"))
        assertEquals(listOf("First add-on", "Second add-on", "Slow add-on"), searchResultGroups(rows, setOf("Movies")).map { it.label })
    }

    @Test fun nativeAddonKeepsMixedKindsInOneRowAndProvidersGroupTogether() {
        val addon = IntegrationConnection("addon:1", "stremio", "account", name = "My add-on", enabled = true, revision = 1, capabilities = emptyList())
        val groups = searchGroups(listOf(card("addon:1"), card("addon:1", "series"), card("simkl"),
            card("simkl", "series").copy(category = "anime")), listOf(addon))
        assertEquals(listOf("My add-on", "Search results"), groups.map { it.label })
        assertEquals(listOf("movie", "series"), groups.first().cards.map { it.identity.kind })
        assertEquals(2, groups.last().cards.size, "one provider's results stay in one group")
    }

    @Test fun rowsWithNothingToShowAreDroppedSoOneEmptyStateRemains() {
        val rows = listOf(SearchResultRow("one", "One", "simkl"), SearchResultRow("two", "Two", "stremio"))
        assertTrue(searchResultGroups(rows).isEmpty())
        assertTrue(searchResultGroups(rows, setOf("Channels")).isEmpty())
        assertEquals("No matching titles", searchNoResultsCopy(rows))
    }

    @Test fun everyProviderFailingLeavesOneFailureStateInsteadOfOneBlockPerProvider() {
        val rows = listOf(SearchResultRow("movies-search", "Movies Search", "stremio", state = "Failed"),
            SearchResultRow("series-search", "Series Search", "stremio", state = "Failed"),
            SearchResultRow("people-movies", "People Search Movies", "stremio", state = "Failed"),
            SearchResultRow("empty-provider", "Empty provider", "stremio", state = "Empty"))
        assertTrue(searchResultGroups(rows).isEmpty())
        assertEquals("This search provider could not respond. Try again.", searchNoResultsCopy(rows))
        assertEquals("No matching titles", searchNoResultsCopy(rows.filter { it.state != "Failed" }))
    }

    @Test fun aFilterThatLeavesOnlyFailedProvidersStillSaysNoMatchingTitles() {
        val rows = listOf(SearchResultRow("movies", "Movie provider", "stremio", state = "Failed"),
            SearchResultRow("channels", "Channel provider", "stremio", cards = listOf(card("stremio", "movie"))))
        assertTrue(searchResultGroups(rows, setOf("Channels")).isEmpty())
        assertEquals("No matching titles", searchNoResultsCopy(rows))
    }

    @Test fun aFilterKeepsOnlyTheProvidersItMatches() {
        val rows = listOf(SearchResultRow("movies", "Movie provider", "stremio", cards = listOf(card("stremio", "movie"))),
            SearchResultRow("channels", "Channel provider", "stremio", cards = listOf(card("stremio", "channel"))))
        assertEquals(listOf("Movie provider", "Channel provider"), searchResultGroups(rows).map { it.label })
        assertEquals(listOf("Movie provider"), searchResultGroups(rows, setOf("Movies")).map { it.label })
        assertEquals(listOf("Channel provider"), searchResultGroups(rows, setOf("Channels")).map { it.label })
    }

    @Test fun providersThatCouldNotAnswerSitBelowTheProvidersThatReturnedResults() {
        val rows = listOf(SearchResultRow("simkl:anime", "Anime", "simkl", state = "Failed"),
            SearchResultRow("simkl:movie", "Movies", "simkl", state = "Failed"),
            SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(card("addon:1"))),
            SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed"))
        assertEquals(listOf("Cinemeta", "Anime", "Movies", "TV Shows"), searchResultGroups(rows).map { it.label })
        assertTrue(searchResultGroups(rows.filter { it.state == "Failed" }).isEmpty())
    }

    @Test fun aProviderThatNeedsCredentialsIsOmittedNotAnError() {
        val rows = listOf(
            SearchResultRow("movies-search", "Movies Search", "stremio", state = "Empty"),
            SearchResultRow("series-search", "Series Search", "stremio", state = "Empty"),
            SearchResultRow("tv-shows", "TV Shows", "stremio", state = "Failed",
                message = "This add-on needs valid credentials to search."))
        assertTrue(searchResultGroups(rows).isEmpty())
        assertEquals("No matching titles", searchNoResultsCopy(rows))
    }

    @Test fun aCredentialsErrorCodeIsOmittedWithoutTheMessage() {
        val rows = listOf(
            SearchResultRow("movies-search", "Movies Search", "stremio", state = "Empty"),
            SearchResultRow("tv-shows", "TV Shows", "stremio", state = "Failed",
                error_code = "credentials_required"))
        assertTrue(searchResultGroups(rows).isEmpty())
        assertEquals("No matching titles", searchNoResultsCopy(rows))
    }

    @Test fun anErrorCodeBeatsTheMessageFallback() {
        val returned = SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(card("addon:1")))
        val failed = SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed",
            message = "This add-on needs valid credentials to search.",
            error_code = "search_failed")
        val groups = searchResultGroups(listOf(returned, failed))
        assertEquals("This search provider could not respond. Try again.", groups.last().message)
    }

    @Test fun aGenuineFailureAmongWorkingProvidersErrorsOnlyThatGroup() {
        val returned = SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(card("addon:1")))
        val failed = SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed")
        val groups = searchResultGroups(listOf(returned, failed))
        assertEquals(listOf("Cinemeta", "TV Shows"), groups.map { it.label })
        assertNull(groups[0].message)
        assertEquals("This search provider could not respond. Try again.", groups[1].message)
        assertTrue(groups[1].cards.isEmpty())
    }

    @Test fun onlyTheGroupsThatFailedAreRetryable() {
        val returned = SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(card("addon:1")))
        val partial = SearchResultRow("addon:2", "Second add-on", "stremio", addon_id = 2, cards = listOf(card("addon:2")), message = "private partial failure")
        val failed = SearchResultRow("simkl:tv", "TV Shows", "simkl", state = "Failed")
        val groups = searchResultGroups(listOf(returned, partial, failed))
        assertEquals(listOf(false, true, true), groups.map { it.failed })
    }

    @Test fun aProviderStillAnsweringIsNotRetryable() {
        val rows = listOf(
            SearchResultRow("addon:1", "Cinemeta", "stremio", addon_id = 1, cards = listOf(card("addon:1"))),
            SearchResultRow("addon:2", "Slow add-on", "stremio", addon_id = 2, state = "Loading"))
        val answering = searchResultGroups(rows).last()
        assertEquals("Searching…", answering.message)
        assertFalse(answering.failed)
    }

    @Test fun catalogBackedRowsUseCleanTypeHeadingsInsteadOfCatalogNames() {
        val rows = listOf(
            SearchResultRow("addon:1:movie:popular", "Popular Movies", "stremio", addon_id = 1, cards = listOf(card("addon:1", "movie"))),
            SearchResultRow("addon:1:series:popular", "Popular Series", "stremio", addon_id = 1, cards = listOf(card("addon:1", "series"))),
            SearchResultRow("addon:1:anime:popular", "Popular Anime", "stremio", addon_id = 1, cards = listOf(card("addon:1", "series").copy(category = "anime"))),
            SearchResultRow("addon:1:channel:popular", "Popular Channels", "stremio", addon_id = 1, cards = listOf(card("addon:1", "channel"))),
        )
        assertEquals(listOf("Movies", "Series", "Anime", "Channels"), searchResultGroups(rows).map { it.label })
    }

    @Test fun catalogTitleFallbackAlsoUsesTypeHeadingsWithoutRenamingProviders() {
        assertEquals("Movies", searchRowLabel(SearchResultRow("popular-movies", "Popular Movies", "stremio")))
        assertEquals("Series", searchRowLabel(SearchResultRow("popular-series", "Popular Series", "stremio")))
        assertEquals("Simkl Anime", searchRowLabel(SearchResultRow("anime", "Simkl Anime", "simkl")))
        assertEquals("Mixed provider · Movies", searchRowLabel(SearchResultRow("mixed-provider", "Mixed provider · Movies", "addon:1")))
    }

    @Test fun episodeCoordinatesDoNotCollide() {
        val first = card("addon", "series").copy(identity = MediaIdentity("same", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)))
        val second = first.copy(identity = first.identity.copy(episode = EpisodeCoordinates("aired", 1, 2)))
        assertNotEquals(searchCardKey(first), searchCardKey(second))
    }
}
