package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.CorrectionStore.Companion.PROFILE
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.FailureKind
import org.viptv.app.state.QuietWork
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.continueWatching
import org.viptv.app.state.correctHistory
import org.viptv.app.state.disconnect
import org.viptv.app.state.isFinished
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.removeFromContinueWatching
import org.viptv.app.state.requestQuiet
import org.viptv.app.state.resumeProgress
import org.viptv.app.state.retryMutation
import org.viptv.app.state.toggleWatched
import org.viptv.app.state.watchedTarget
import org.viptv.engine.wire.Card
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalCorrectionTest {
    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Device(vararg places: Pair<Int, Long>) : AutoCloseable {
        val clock = ControllerClock()
        val store = CorrectionStore(*places)
        var broken = false
        private var held: CompletableDeferred<Unit>? = null
        private var native = store.connection()
        lateinit var controller: ApplicationController private set

        val state get() = controller.state.value
        val continuing get() = assertNotNull(state.home).rows.find { it.id == CONTINUE_ROW }?.cards.orEmpty()

        init { start() }

        // A held read answers with what the store had when the read began.
        private suspend fun <T> late(read: suspend () -> T): T {
            val release = held
            return read().also { release?.await() }
        }

        private fun start() {
            val waiting = clock.waitingFor(native)
            val device = object : LocalConnection by waiting {
                override suspend fun refreshHome(profile: String) = late { waiting.refreshHome(profile) }
                override suspend fun history(profile: String) = late { waiting.history(profile) }
                override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = late { waiting.detailPage(profile, card, offset, limit) }
                override suspend fun correctProgress(profile: String, display: HistoryDisplay, correction: HistoryCorrection) =
                    run { check(!broken) { "the store is closed" }; waiting.correctProgress(profile, display, correction) }
                override fun close() = Unit
            }
            controller = ApplicationController(clock.scope, NoSession)
            controller.local = device
            controller.accept(clock.act { device.bootstrap(PROFILE) })
            clock.settle()
        }

        fun restart() {
            controller.disconnect()
            clock.settle()
            native.close()
            native = store.connection()
            start()
        }

        fun hold() { held = CompletableDeferred() }

        fun release(again: Boolean) {
            val waiting = assertNotNull(held)
            held = if (again) CompletableDeferred() else null
            waiting.complete(Unit)
            clock.settle()
        }

        fun open(screen: Screen) { controller.navigate(screen); clock.settle() }

        fun history(): List<HistoryDisplay> { open(Screen.Home); open(Screen.History); return state.history }

        override fun close() {
            held?.complete(Unit)
            controller.disconnect()
            clock.close()
            native.close()
            store.close()
        }
    }

    private fun onDevice(vararg places: Pair<Int, Long>, test: Device.() -> Unit) = Device(*places).use(test)

    private fun Device.stands(what: String, vararg expected: Pair<String, Double?>) {
        for (moment in listOf("at once", "after a restart")) {
            assertEquals(expected.toList(), continuing.map { it.identity.id to it.progress }, "$what, $moment")
            if (moment == "at once") restart()
        }
    }

    @Test fun anEpisodeMarkedWatchedHandsOverToTheNextOneAndUnwatchedBringsItBack() = onDevice(1 to 400_000L) {
        val first = continuing.single()
        controller.toggleWatched(first)
        assertTrue(continuing.single().isFinished(), "the card waits for the store")
        clock.settle()
        stands("marked watched", "show:1:2" to null)

        val next = continuing.single()
        controller.toggleWatched(next)
        clock.settle()
        stands("the next one marked without having been played", "show:1:3" to null)

        val rows = history()
        assertEquals(listOf("show:1:2", "show:1:1"), rows.map { it.entry.card.identity.id })
        assertTrue(rows.all { it.watched })
        controller.correctHistory(rows.first(), HistoryCorrection.Unwatched)
        assertFalse(state.history.first().watched, "the row waits for the store")
        clock.settle()
        stands("marked unwatched", "show:1:2" to 0.0)
        assertEquals(listOf(false to 0.0, true to 1_000.0), history().map { it.watched to it.position })
    }

    @Test fun aPlaceSetInHistoryIsWhereItResumesAndNinetyPercentFinishesIt() = onDevice(1 to 400_000L) {
        controller.correctHistory(history().single(), HistoryCorrection.Position(600))
        assertEquals(600.0, state.history.single().position)
        clock.settle()
        stands("set to 600 seconds", "show:1:1" to 0.6)

        controller.correctHistory(history().single(), HistoryCorrection.Position(900))
        assertTrue(state.history.single().watched)
        clock.settle()
        stands("set to 90 %", "show:1:2" to null)
        assertTrue(history().single().watched)
    }

    @Test fun aChangeTheStoreRefusesPutsEverythingBackAndRetrySavesIt() = onDevice(1 to 400_000L) {
        val row = history().single()
        val target = watchedTarget(row.entry.card)
        broken = true
        for ((correction, reason) in listOf(
            HistoryCorrection.Watched to "Could not mark this title watched. Try again.",
            HistoryCorrection.Unwatched to "Could not mark this title unwatched. Try again.",
            HistoryCorrection.Position(600) to "Could not set where this title resumes. Try again.",
        )) {
            val before = state.history to continuing
            controller.correctHistory(row, correction)
            assertFalse(before == state.history to continuing, "$correction waits for the store")
            clock.settle()
            assertEquals(before, state.history to continuing, "$correction")
            assertEquals(reason, state.mutations.failure(target))
            assertEquals(FailureKind.NoAnswer, state.mutations.failed(target)?.kind)
        }
        broken = false
        controller.retryMutation(target)
        clock.settle()
        assertNull(state.mutations.failure(target))
        stands("retried", "show:1:1" to 0.6)
    }

    @Test fun aCorrectedRowKeepsItsPlaceUntilHistoryIsReadAgain() = onDevice(1 to 400_000L, 2 to 400_000L) {
        val rows = history().map { it.entry.card.identity.id }
        controller.correctHistory(state.history.last(), HistoryCorrection.Watched)
        clock.settle()
        assertEquals(rows, state.history.map { it.entry.card.identity.id })
        assertEquals(rows.reversed(), history().map { it.entry.card.identity.id })
    }

    @Test fun continueWatchingMovesOnBeforeASlowAddonAnswers() = onDevice(1 to 400_000L) {
        hold()
        controller.toggleWatched(continuing.single())
        clock.settle()
        assertEquals(listOf("show:1:2"), continuing.map { it.identity.id })
    }

    @Test fun aTitleTakenOffContinueWatchingStaysOffWhenItIsMarked() = onDevice(1 to 400_000L) {
        controller.removeFromContinueWatching(continuing.single())
        clock.settle()
        for (correction in listOf(HistoryCorrection.Watched, HistoryCorrection.Unwatched, HistoryCorrection.Position(600))) {
            controller.correctHistory(history().single(), correction)
            clock.settle()
            stands("$correction")
        }
    }

    @Test fun aRefreshThatBeganBeforeACorrectionDoesNotUndoIt() {
        for ((correction, expected) in listOf(HistoryCorrection.Watched to ("show:1:2" to null), HistoryCorrection.Unwatched to ("show:1:1" to null),
            HistoryCorrection.Position(600) to ("show:1:1" to 0.6))) onDevice(1 to 400_000L) {
            val row = history().single()
            open(Screen.Home)
            hold()
            controller.requestQuiet(QuietWork.Refresh)
            clock.settle()
            controller.correctHistory(row, correction)
            clock.settle()
            fun shows(at: String) {
                assertEquals(listOf(expected), continuing.map { it.identity.id to it.resumeProgress() }, "Home, $correction, $at")
                assertEquals(listOf(expected), state.continueWatching?.cards?.map { it.identity.id to it.resumeProgress() }, "the page, $correction, $at")
            }
            shows("while the refresh waits")
            release(again = true)
            shows("after the older refresh")
            release(again = false)
            shows("after the next refresh")
        }
    }

    @Test fun aHistoryReadThatBeganBeforeACorrectionDoesNotUndoIt() = onDevice(1 to 400_000L) {
        val row = history().single()
        hold()
        controller.requestQuiet(QuietWork.Refresh)
        clock.settle()
        release(again = true)
        controller.correctHistory(row, HistoryCorrection.Watched)
        clock.settle()
        release(again = true)
        assertEquals(listOf(true to 1_000.0), state.history.map { it.watched to it.position })
        release(again = false)
        assertEquals(listOf(true to 1_000.0), history().map { it.watched to it.position })
    }

    @Test fun aTitlePageReadThatBeganBeforeACorrectionDoesNotUndoIt() = onDevice(1 to 400_000L) {
        controller.open(store.series)
        clock.settle()
        fun watched() = assertNotNull(state.detail).episodes.filter { it.isFinished() }.map { it.identity.id }
        val episode = assertNotNull(state.detail).episodes.single { it.identity.id == "show:1:1" }
        assertEquals(emptyList(), watched())
        hold()
        controller.requestQuiet(QuietWork.Refresh, detail = true)
        clock.settle()
        release(again = true)
        controller.toggleWatched(episode)
        clock.settle()
        release(again = true)
        assertEquals(listOf("show:1:1"), watched())
        release(again = false)
        assertEquals(listOf("show:1:1"), watched())
    }

    @Test fun aRefreshDuringARefusedChangeLeavesNothingOfItBehind() = onDevice(1 to 400_000L) {
        val row = history().single()
        open(Screen.Home)
        val before = continuing.map { it.identity.id to it.progress }
        hold()
        controller.requestQuiet(QuietWork.Refresh)
        clock.settle()
        broken = true
        controller.correctHistory(row, HistoryCorrection.Watched)
        clock.settle()
        assertEquals(before, continuing.map { it.identity.id to it.progress })
        release(again = false)
        assertEquals(before, continuing.map { it.identity.id to it.progress })
        assertFalse(continuing.any { it.isFinished() })
    }
}
