package org.viptv.app

import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.NOTICE_UNDO_LABEL
import org.viptv.app.features.continuewatching.REMOVE_CONTINUE_LABEL
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationPhase
import org.viptv.app.state.NoticeAction
import org.viptv.app.state.Screen
import org.viptv.app.state.continueTarget
import org.viptv.app.state.continueWatching
import org.viptv.app.state.isFinished
import org.viptv.app.state.removeFromContinueWatching
import org.viptv.app.state.toggleWatched
import org.viptv.app.state.undoRemoval
import org.viptv.app.state.watchedTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class ListChangeNotSavedTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = settingsLayouts

    private fun app(surface: TestSurface = Surfaces.phone, check: RetryApp.() -> Unit) = RetryApp(surface, images, density = 1f).use {
        it.server.answers[VISIBILITY] = hiddenFromContinue
        it.check()
    }

    private val RetryApp.shown get() = state.continueWatching?.cards.orEmpty()

    @Test @Each("layouts") fun anUndoThatGotNoAnswerIsRepeatedFromTheNotice(surface: TestSurface) = app(surface) {
        list(Screen.ContinueWatching)
        removeFirstCard(REMOVE_CONTINUE_LABEL)
        server.unreachable = { it.startsWith(VISIBILITY) }
        tap(NOTICE_UNDO_LABEL)
        until("Retry") { again() != null }
        assertNull(control(FIRST_CARD), "the server still has the title off the list")
        server.unreachable = { false }
        server.gone = emptySet()
        pressAgain()
        until("the title") { control(FIRST_CARD) != null && state.mutations.entries.isEmpty() }
        frames(40)
        assertNull(state.notice, "the notice stays after the title came back")
        if (surface.television) assertEquals(listOf("Continue Watching"), focused(), "the remote did not go back to the page")
    }

    @Test fun anUndoWhileTheRemovalFailsHasNothingToReport() = app {
        list(Screen.ContinueWatching)
        val before = shown
        server.unreachable = { it.startsWith(VISIBILITY) }
        held {
            controller.removeFromContinueWatching(before.first())
            frames(4)
            controller.undoRemoval()
            frames(4)
            assertEquals(before, shown)
        }
        until("the answers") { state.mutations.entries.none { it.value.phase == MutationPhase.Running } }
        clock.settle()
        assertEquals(before, shown)
        assertTrue(state.mutations.entries.isEmpty(), "the title is where the viewer wants it: ${state.mutations}")
        assertNull(state.notice)
    }

    @Test fun aRemovalThatFailsLeavesTheNextOnesUndo() = app {
        list(Screen.ContinueWatching)
        val (first, second) = shown
        var refused = false
        server.refusing = { ask -> (ask.startsWith(VISIBILITY) && !refused).also { if (it) refused = true } }
        held {
            controller.removeFromContinueWatching(first)
            frames(4)
            controller.removeFromContinueWatching(second)
            frames(4)
        }
        until("the refusal") { state.mutations.failure(continueTarget(first)) != null }
        clock.settle()
        assertTrue(first in shown && second !in shown)
        assertEquals(second, state.continueUndo?.card)
        assertEquals(NoticeAction.Undo, state.notice?.action)
    }

    @Test fun aTitleReadsWatchedAtOnceAndGoesBackWhenThatIsRefused() = app {
        list(Screen.Home)
        fun copies() = state.home!!.rows.flatMap { it.cards }.filter { it.identity == firstCard.identity }
        val before = copies()
        server.refusing = { it.startsWith(CORRECTION) }
        held {
            controller.toggleWatched(assertNotNull(before.firstOrNull()))
            assertTrue(copies().all { it.isFinished() }, "the badge waits for the server")
            frames(4)
        }
        until("the refusal") { state.mutations.failed(watchedTarget(firstCard)) != null }
        assertEquals(FailureKind.Refused, state.mutations.failed(watchedTarget(firstCard))?.kind)
        assertEquals(before, copies())
    }
}
