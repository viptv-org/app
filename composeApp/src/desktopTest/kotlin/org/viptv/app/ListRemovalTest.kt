package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.ListRemovalHost.Companion.continueCard
import org.viptv.app.ListRemovalHost.Companion.libraryCard
import org.viptv.app.ListRemovalHost.Companion.series
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ListRemovalTest {
    private fun CoroutineScope.controller(host: ListRemovalHost, screen: Screen) =
        ApplicationController(this, host.sessionStore).also {
            it.connection = host.remote
            it.mutable.value = ApplicationState(screen = screen, selectedProfile = "1", preferences = PreferencesSnapshot())
        }

    private suspend fun until(what: String, condition: () -> Boolean) =
        awaitState(what = what) { condition() }

    private fun libraryPage(host: ListRemovalHost) = LibrarySnapshot(ListRemovalHost.scope, 1,
        defaultLibraryQuery(), host.libraryCards, complete = true, availability = Availability.AVAILABLE)

    @Test fun removingATitleFromMyListSendsOneDeleteAndDropsTheCard() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.Library)
            controller.mutable.value = controller.state.value.copy(library = host.libraryCards, libraryPage = libraryPage(host))
            controller.removeFromMyList(libraryCard(2))
            controller.finishWork()
            assertEquals(listOf("series/tt0000002"), host.deletes.toList(), "exactly one DELETE, for that title")
            val state = controller.state.value
            assertEquals(listOf("Show 01", "Show 03"), state.libraryPage?.cards?.map { it.title })
            assertEquals(listOf("Show 01", "Show 03"), state.library.map { it.title })
            assertFalse(state.isSaved(libraryCard(2)), "the removed title is no longer saved")
            assertNull(state.error)
        }
    }

    @Test fun removingATitleFromContinueWatchingHidesItAndUndoRestoresItsPlace() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.ContinueWatching)
            controller.mutable.value = controller.state.value.copy(
                continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", host.continueCards, next = null)))
            controller.removeFromContinueWatching(continueCard(2))
            until("the hide request") { host.visibility.size == 1 }
            val removed = controller.state.value
            assertEquals(listOf("Show 01", "Show 03", "Show 04"), removed.continueWatching?.cards?.map { it.title },
                "the card leaves the list without a reload")
            assertEquals(continueCard(2), removed.continueUndo?.card)
            assertEquals(1, removed.continueUndo?.index, "Undo needs the position the card had")
            val hide = host.visibility.single()
            assertEquals(continueCard(2).identity, Json.decodeFromJsonElement<MediaIdentity>(hide["identity"]!!))
            assertEquals(series(2), Json.decodeFromJsonElement<MediaIdentity>(hide["parent_identity"]!!))
            assertTrue(hide["hidden"]!!.jsonPrimitive.boolean)
            assertEquals(continueCard(2).metadata_origin, Json.decodeFromJsonElement<MetadataOrigin>(hide["metadata_origin"]!!),
                "the host needs the scoped selector for an origin-bearing entry")

            controller.undoRemoveFromContinueWatching()
            until("the show request") { host.visibility.size == 2 }
            val restored = controller.state.value
            assertEquals(host.continueCards, restored.continueWatching?.cards, "Undo puts the card back at its position")
            assertNull(restored.continueUndo)
            val show = host.visibility[1]
            assertEquals(series(2), Json.decodeFromJsonElement<MediaIdentity>(show["identity"]!!),
                "Undo shows the title the host resolved")
            assertFalse(show["hidden"]!!.jsonPrimitive.boolean)
        }
    }

    @Test fun aRefusedHidePutsTheCardBackAndReportsIt() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.ContinueWatching)
            controller.mutable.value = controller.state.value.copy(
                continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", host.continueCards, next = null)))
            host.refuseVisibility = true
            controller.removeFromContinueWatching(continueCard(2))
            until("the failure") { controller.state.value.mutations.failure(continueTarget(continueCard(2))) != null }
            assertEquals(host.continueCards, controller.state.value.continueWatching?.cards,
                "a refused hide restores the card")
            assertNull(controller.state.value.continueUndo)
        }
    }

    @Test fun theHomeContinueRowFollowsTheRemovalAndTheUndo() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.ContinueWatching)
            val row = HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = "continue",
                title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = host.continueCards)
            controller.mutable.value = controller.state.value.copy(
                continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", host.continueCards, next = null)),
                home = HomeSnapshot(ListRemovalHost.scope, 1, rows = listOf(row), complete = true))
            controller.removeFromContinueWatching(continueCard(2))
            until("the hide") { host.visibility.size == 1 }
            assertEquals(listOf("Show 01", "Show 03", "Show 04"),
                controller.state.value.home?.rows?.single()?.cards?.map { it.title }, "Home stops offering the title")
            controller.undoRemoveFromContinueWatching()
            assertEquals(host.continueCards, controller.state.value.home?.rows?.single()?.cards,
                "and Undo puts it back where it was")
        }
    }

    @Test fun removingFromTheHomeShelfWorksBeforeThePageIsLoaded() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.Home)
            val row = HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = "continue",
                title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = host.continueCards)
            controller.mutable.value = controller.state.value.copy(
                home = HomeSnapshot(ListRemovalHost.scope, 1, rows = listOf(row), complete = true))
            controller.removeFromContinueWatching(continueCard(2))
            until("the hide") { host.visibility.size == 1 }
            val removed = controller.state.value
            assertNull(removed.continueWatching, "the shelf removals never need the page's own list")
            assertEquals(listOf("Show 01", "Show 03", "Show 04"),
                removed.home?.rows?.single()?.cards?.map { it.title }, "the card leaves the shelf")
            assertEquals(1, removed.continueUndo?.index, "Undo needs the position the card had on the shelf")
            assertEquals(REMOVED_FROM_CONTINUE, removed.notice?.text, "the shelf offers the same Undo")
            assertEquals(NoticeAction.Undo, removed.notice?.action)

            controller.undoRemoveFromContinueWatching()
            until("the show") { host.visibility.size == 2 }
            assertEquals(host.continueCards, controller.state.value.home?.rows?.single()?.cards,
                "Undo puts the shelf card back where it was")
            assertNull(controller.state.value.continueUndo)
        }
    }

    @Test fun theLastCardLeavingTheHomeShelfEmptiesTheRow() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.Home)
            val last = continueCard(2)
            val row = HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = "continue",
                title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(last))
            controller.mutable.value = controller.state.value.copy(
                home = HomeSnapshot(ListRemovalHost.scope, 1, rows = listOf(row), complete = true))
            controller.removeFromContinueWatching(last)
            until("the hide") { host.visibility.size == 1 }
            assertEquals(RowState.EMPTY, controller.state.value.home?.rows?.single()?.state,
                "the shelf the last card left is gone")
            controller.undoRemoveFromContinueWatching()
            until("the show") { host.visibility.size == 2 }
            assertEquals(listOf(last), controller.state.value.home?.rows?.single()?.cards)
            assertEquals(RowState.READY, controller.state.value.home?.rows?.single()?.state)
        }
    }

    @Test fun aRefusedHidePutsTheCardBackOnTheHomeShelf() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.Home)
            val row = HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = "continue",
                title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = host.continueCards)
            controller.mutable.value = controller.state.value.copy(
                home = HomeSnapshot(ListRemovalHost.scope, 1, rows = listOf(row), complete = true))
            host.refuseVisibility = true
            controller.removeFromContinueWatching(continueCard(2))
            until("the failure") { controller.state.value.mutations.failure(continueTarget(continueCard(2))) != null }
            assertEquals(host.continueCards, controller.state.value.home?.rows?.single()?.cards,
                "a refused hide puts the shelf card back")
            assertNull(controller.state.value.continueUndo)
        }
    }

    @Test fun aCardOnNoListIsNeverRemoved() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.Home)
            val row = HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = "continue",
                title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = host.continueCards)
            controller.mutable.value = controller.state.value.copy(
                home = HomeSnapshot(ListRemovalHost.scope, 1, rows = listOf(row), complete = true))
            controller.removeFromContinueWatching(libraryCard(1))
            assertEquals(0, host.visibility.size, "a title the shelf never offered is not hidden")
            assertEquals(host.continueCards, controller.state.value.home?.rows?.single()?.cards)
            assertNull(controller.state.value.continueUndo)
        }
    }

    @Test fun aRefusedRemovalRestoresItsCardWithoutDroppingAnotherRemovalsOffer() {
        val newer = ContinueUndo("1", continueCard(3), 2)
        val state = ApplicationState(selectedProfile = "1", continueUndo = newer,
            continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", listOf(continueCard(1)), next = null)))
        val restored = state.withContinueCardRestored(ContinueUndo("1", continueCard(2), 1), clearOffer = false)
        assertEquals(listOf(continueCard(1), continueCard(2)), restored.continueWatching?.cards)
        assertSame(newer, restored.continueUndo, "the newer removal keeps its own offer")
        assertNull(state.withContinueCardRestored(ContinueUndo("1", continueCard(2), 1)).continueUndo,
            "Undo itself clears the offer")
    }

    @Test fun aSecondRemovalReplacesTheUndoOffer() = runBlocking<Unit> {
        ListRemovalHost().use { host ->
            val controller = controller(host, Screen.ContinueWatching)
            controller.mutable.value = controller.state.value.copy(
                continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", host.continueCards, next = null)))
            controller.removeFromContinueWatching(continueCard(2))
            until("the first hide") { host.visibility.size == 1 }
            controller.removeFromContinueWatching(continueCard(3))
            until("the second hide") { host.visibility.size == 2 }
            assertEquals(continueCard(3), controller.state.value.continueUndo?.card)
            assertEquals(listOf("Show 01", "Show 04"), controller.state.value.continueWatching?.cards?.map { it.title })
        }
    }
}
