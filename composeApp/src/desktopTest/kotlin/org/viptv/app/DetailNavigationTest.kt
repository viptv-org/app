package org.viptv.app

import kotlin.test.*
import org.viptv.app.state.*
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.engine.wire.*

class DetailNavigationTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun journey(start: ApplicationState, path: (ApplicationController) -> Unit) =
        ControllerClock().use { clock ->
            val controller = ApplicationController(clock.scope, store)
            controller.mutable.value = start
            clock.act { path(controller) }
            controller
        }

    @Test fun sourceBackReturnsToLiveWithoutStartingAnotherCatalogRequest() {
        val controller = journey(ApplicationState(screen = Screen.Sources, sourceReturnScreen = Screen.Live,
            busy = true, findingSources = true).answering(Screen.Live)) { c ->
            c.navigateBack()
            assertEquals(Screen.Live, c.state.value.screen)
            assertFalse(c.state.value.busy)
            assertFalse(c.state.value.findingSources)
            assertNull(c.job)
        }
        assertEquals(Screen.Live, controller.state.value.screen)
    }

    @Test fun relatedTitleBackRestoresPriorDetailThenOriginalSearch() {
        val card = Card(identity = MediaIdentity("title", "series", emptyList()), provider_id = "provider", title = "Title", badges = emptyList())
        val prior = DetailSnapshot(item = card, episodes = emptyList())
        val controller = journey(ApplicationState(screen = Screen.Details, searchTerm = "Naruto", results = listOf(card),
            detailReturnScreen = Screen.Search, detail = prior.copy(item = card.copy(title = "Related")),
            detailHistory = listOf(DetailVisit(prior)))) { c ->
            c.navigateBack()
            assertEquals(prior, c.state.value.detail)
            assertEquals(Screen.Details, c.state.value.screen)
            c.navigateBack()
        }
        assertEquals(Screen.Search, controller.state.value.screen)
        assertEquals("Naruto", controller.state.value.searchTerm)
        assertEquals(listOf(card), controller.state.value.results)
    }
}
