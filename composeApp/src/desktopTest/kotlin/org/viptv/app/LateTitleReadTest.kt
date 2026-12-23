package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class LateTitleReadTest {
    private val left = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Left", badges = emptyList())
    private val shown = Card(MediaIdentity("tt2", "movie", emptyList()), provider_id = "addon:1", title = "Shown", badges = emptyList())
    private val under = left.copy(identity = left.identity.copy(id = "tt3"), title = "Under")
    private val finished = left.copy(identity = MediaIdentity("tt1:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        parent_identity = left.identity, badges = listOf("Watched"))

    private class Titles(fixture: LocalSetupFixture) : LocalConnection by fixture.local {
        private class Read(val id: String, val answer: CompletableDeferred<Unit>)
        private val waiting = ArrayDeque<Read>()
        val asked = RecordedList<String>()
        var failing: String? = null
        val failures = mutableMapOf<String, List<AddonFailure>>()
        val pending get() = waiting.isNotEmpty()

        fun answer(id: String? = null) {
            val answered = waiting.filter { id == null || it.id == id }
            waiting.removeAll(answered)
            answered.forEach { it.answer.complete(Unit) }
        }

        override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
            val id = (card.parent_identity ?: card.identity).id
            val read = Read(id, CompletableDeferred())
            asked += id
            waiting += read
            withContext(NonCancellable) { read.answer.await() }
            if (failing == id) throw LocalFailure("$id did not load")
            return DetailSnapshot(card.copy(description = "$id loaded"), episodes = emptyList(),
                seasons = listOf(EpisodeSeason(2, 1, 0)), failures = failures[id].orEmpty())
        }
        override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = detail(profile, card, offset)
    }

    private inner class Viewer(start: Screen = Screen.Home) : AutoCloseable {
        private val clock = StandardTestDispatcher()
        private val scope = CoroutineScope(SupervisorJob() + clock)
        private val fixture = LocalSetupFixture()
        val titles = Titles(fixture)
        val controller = ApplicationController(scope, fixture.store).also {
            it.local = titles
            it.mutable.value = ApplicationState(screen = start, selectedProfile = "1", localMode = true)
        }
        val state get() = controller.state.value

        fun act(action: ApplicationController.() -> Unit) { controller.action(); clock.scheduler.runCurrent() }
        fun answer(card: Card) { titles.answer(card.identity.id); clock.scheduler.runCurrent() }
        fun answerAll() { while (titles.pending) { titles.answer(); clock.scheduler.runCurrent() } }
        fun load(action: ApplicationController.() -> Unit) { act(action); answerAll() }

        fun assertLoaded(card: Card, how: String) {
            assertEquals(Screen.Details, state.screen, how)
            assertEquals(card.identity, state.detail?.item?.identity, how)
            assertEquals("${card.identity.id} loaded", state.detail?.item?.description, "$how: the title has its own details")
            assertEquals(1, state.detail?.seasons?.size, "$how: the title has its seasons")
            assertFalse(state.detailShell, "$how: nothing keeps loading")
            assertNull(state.error, how)
            assertNull(state.pendingAction, "$how: no card keeps spinning")
        }

        override fun close() { scope.cancel(); fixture.close(controller) }
    }

    @Test fun aLateAnswerNeverReplacesTheTitleTheViewerMovedTo() {
        val ways = mapOf<String, Viewer.() -> Unit>(
            "opening another title" to { act { open(left) }; act { open(shown) } },
            "opening a title over a linked one" to { act { openWebLocation(WebLocation(Screen.Details, title = TitleLink.of(left))) }; act { open(shown) } },
            "opening a title while a finished card looks for its next episode" to { act { continueTitle(finished) }; act { open(shown) } },
            "Back to the title underneath" to { load { open(shown) }; act { open(left) }; act { navigateBack() } },
            "Back to a linked title" to {
                load { openWebLocation(WebLocation(Screen.Details, title = TitleLink.of(shown))) }
                act { open(left) }; act { navigateBack() }
            },
            "Forward to the title ahead" to { act { open(left) }; load { open(shown) }; act { navigateBack() }; act { navigateForward() } },
            "Back after Forward" to { load { open(shown) }; load { open(left) }; act { navigateBack() }; act { navigateForward() }; act { navigateBack() } },
        )
        for ((how, moves) in ways) Viewer().use { viewer ->
            viewer.moves()
            assertEquals(shown.identity, viewer.state.detail?.item?.identity, "$how: the title is on screen at once")
            viewer.answer(shown); viewer.answer(left); viewer.answerAll()
            viewer.assertLoaded(shown, how)
        }
    }

    @Test fun backLoadsATitleThatWasLeftWhileItWasLoading() {
        val ways = mapOf<String, Viewer.() -> Unit>(
            "opening another title over it" to { load { open(under) }; act { open(left, DetailFocus(2)) }; load { open(shown) } },
            "Forward steps in a row" to {
                load { open(under) }; load { open(left, DetailFocus(2)) }; load { open(shown) }
                repeat(3) { act { navigateBack() } }
                assertEquals(Screen.Movies, state.screen)
                repeat(3) { act { navigateForward() } }; answerAll()
            },
        )
        for ((how, moves) in ways) Viewer(Screen.Movies).use { viewer ->
            viewer.moves()
            viewer.assertLoaded(shown, how)
            viewer.act { navigateBack() }
            assertEquals(left.identity, viewer.state.detail?.item?.identity, how)
            assertTrue(viewer.state.detailShell, "$how: the page shows that it is loading")
            viewer.answerAll()
            viewer.assertLoaded(left, how)
            assertEquals(DetailFocus(2), viewer.state.detailFocus, "$how: on the season it was left on")
            viewer.act { navigateBack() }
            viewer.assertLoaded(under, how)
            viewer.act { navigateBack() }
            assertEquals(Screen.Movies, viewer.state.screen, how)
        }
    }

    @Test fun backShowsTheSeasonAndAddonNoticeOfTheTitleItReturnsTo() = Viewer(Screen.Movies).use { viewer ->
        val notice = listOf(AddonFailure(1, "First", "addon_timeout"))
        viewer.titles.failures[shown.identity.id] = notice
        viewer.titles.failures[left.identity.id] = listOf(AddonFailure(2, "Second", "addon_timeout"))
        viewer.load { open(shown, DetailFocus(1)) }
        viewer.load { open(left, DetailFocus(2)) }
        viewer.act { navigateBack() }
        viewer.assertLoaded(shown, "Back")
        assertEquals(DetailFocus(1), viewer.state.detailFocus)
        assertEquals(notice, viewer.state.detailFailures)
    }

    @Test fun retryAfterBackReadsTheTitleOnScreen() = Viewer(Screen.Movies).use { viewer ->
        viewer.act { open(left) }
        viewer.act { open(shown) }
        viewer.act { playTitle(shown) }
        viewer.act { navigateBack() }
        viewer.act { navigateBack() }
        viewer.titles.failing = left.identity.id
        viewer.answerAll()
        assertEquals(left.identity, viewer.state.detail?.item?.identity)
        assertNotNull(viewer.state.error, "the read failed")
        viewer.titles.failing = null
        viewer.titles.asked.clear()
        viewer.load { retryDetails() }
        assertEquals(listOf(left.identity.id), viewer.titles.asked.toList())
        viewer.assertLoaded(left, "Retry")
    }
}
