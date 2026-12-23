package org.viptv.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.loadTrendingSearches
import org.viptv.app.state.openSearchResult
import org.viptv.app.state.search
import org.viptv.app.state.submitSearch
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchRecentsTest {
    private fun card(id: String, title: String, kind: String = "movie") =
        Card(MediaIdentity(id, kind, emptyList()), provider_id = "addon:1", title = title, badges = emptyList())

    private class Fixture : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        })
        override fun close() { scope.cancel() }
    }

    @Test fun typingAcrossDebounceTicksDoesNotRecordPrefixesAndSubmitRecordsOnce() = runBlocking {
        Fixture().use { fixture ->
            val controller = fixture.controller
            controller.mutable.value = ApplicationState(screen = Screen.Search, selectedProfile = "profile")
            for (prefix in listOf("S", "Se", "Sev", "Seve", "Severance")) {
                controller.search(prefix)
                delay(350)
                controller.job?.join()
            }
            assertTrue(controller.state.value.recentSearches.isEmpty(),
                "typing recorded prefixes: ${controller.state.value.recentSearches}")

            controller.submitSearch()
            assertEquals(listOf("Severance"), controller.state.value.recentSearches)
            controller.submitSearch()
            assertEquals(listOf("Severance"), controller.state.value.recentSearches, "submitting the same term records it once")
        }
    }

    @Test fun openingAResultRecordsTheSubmittedTermOnce() = runBlocking {
        Fixture().use { fixture ->
            val controller = fixture.controller
            controller.mutable.value = ApplicationState(screen = Screen.Search, selectedProfile = "profile", searchTerm = "Severance")
            controller.openSearchResult(card("severance", "Severance", "series"))
            controller.job?.join()
            assertEquals(listOf("Severance"), controller.state.value.recentSearches)
        }
    }

    @Test fun trendingSearchesSkipContinueWatchingAndMyList() = runBlocking {
        Fixture().use { fixture ->
            val controller = fixture.controller
            controller.mutable.value = ApplicationState(selectedProfile = "profile", home = HomeSnapshot(
                Scope("remote", "owner", "profile", 1), 1, rows = listOf(
                    HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY,
                        cards = listOf(card("resume", "Private Resume"))),
                    HomeRow(id = "favorites", title = "My List", provider_id = "library", state = RowState.READY,
                        cards = listOf(card("saved", "Private Saved"))),
                    HomeRow(id = "addon:1:movie:popular", title = "Popular Movies", provider_id = "addon:1", state = RowState.READY,
                        cards = listOf(card("public-1", "Public One"), card("public-2", "Public Two"))),
                ), complete = true))
            controller.loadTrendingSearches()
            assertEquals(listOf("Public One", "Public Two"), controller.state.value.trendingSearches)
        }
    }

    @Test fun trendingSearchesStayEmptyWithoutANonPersonalRow() = runBlocking {
        Fixture().use { fixture ->
            val controller = fixture.controller
            controller.mutable.value = ApplicationState(selectedProfile = "profile", home = HomeSnapshot(
                Scope("remote", "owner", "profile", 1), 1, rows = listOf(
                    HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY,
                        cards = listOf(card("resume", "Private Resume"))),
                    HomeRow(id = "library", title = "My List", provider_id = "library", state = RowState.READY,
                        cards = listOf(card("saved", "Private Saved"))),
                ), complete = true))
            controller.loadTrendingSearches()
            assertTrue(controller.state.value.trendingSearches.isEmpty())
        }
    }
}
