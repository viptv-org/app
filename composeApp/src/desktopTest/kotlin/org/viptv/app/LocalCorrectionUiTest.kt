package org.viptv.app

import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.ProgressCorrection
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.MARK_UNWATCHED_LABEL
import org.viptv.app.features.home.MARK_WATCHED_LABEL
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.isFinished
import org.viptv.app.state.watchedTarget
import org.viptv.engine.wire.HistoryEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class LocalCorrectionUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = settingsLayouts
    private val reopened = listOf(Surfaces.phone, Surfaces.tv)
    private val captures = System.getenv("VIPTV_RETRY_RENDERS") != null

    private class Device(app: RetryApp, fixture: LocalSetupFixture) : LocalConnection by app.clock.waitingFor(fixture.native) {
        private val server = app.server
        val asked = EngineRequests<String>()
        var broken = false

        override suspend fun refreshHome(profile: String) = server.home()
        override suspend fun continuation(profile: String, offset: Int, limit: Int) = null
        override suspend fun history(profile: String) = List(6) { HistoryDisplay(HistoryEntry(server.card("movie", it), 1_780_000_000_000L), "Today", 600.0, 6000.0, resumeActive = true) }
        override suspend fun correctProgress(profile: String, display: HistoryDisplay, correction: HistoryCorrection): ProgressCorrection {
            asked += "$correction ${display.entry.card.title} for $profile"
            check(!broken) { "the store is closed" }
            val watched = correction == HistoryCorrection.Watched
            return ProgressCorrection(if (watched) display.duration else 0.0, display.duration, watched, resumeActive = false, completionOnly = false, watchDateKnown = true)
        }
    }

    private fun app(surface: TestSurface, check: RetryApp.(Device) -> Unit) {
        val fixture = LocalSetupFixture()
        RetryApp(surface, images, density = if (captures) surface.density else 1f).use { app ->
            try {
                val device = Device(app, fixture)
                app.controller.connection = null
                app.controller.local = device
                app.controller.mutable.value = app.state.copy(localMode = true)
                app.check(device)
            } finally { fixture.close(app.controller) }
        }
    }

    private fun RetryApp.saved() {
        until("the store") { state.mutations.entries.isEmpty() }
        clock.settle()
        frames(30)
    }

    @Test @Each("layouts") fun theTitleMenuMarksATitleWithoutAnAccount(surface: TestSurface) = app(surface) { device ->
        list(Screen.Home)
        openTitleMenu(FIRST_CARD)
        capture("local-title-menu")
        tap(MARK_WATCHED_LABEL)
        saved()
        assertEquals(listOf("Watched $FIRST_CARD for 1"), device.asked.snapshot())
    }

    @Test @Each("layouts") fun historyMarksATitleAndSetsItsPlaceWithoutAnAccount(surface: TestSurface) = app(surface) { device ->
        list(Screen.History)
        capture("local-history")
        assertFalse(says("need a server"), "$surface: ${labels()}")
        openHistoryMenu()
        capture("local-history-menu")
        until("both corrections") { control(MARK_WATCHED_LABEL) != null && control("Resume at…") != null }
        tap(MARK_WATCHED_LABEL)
        assertTrue(state.history.first().watched, "$surface: the row waits for the store")
        saved()
        openHistoryMenu()
        tap(MARK_UNWATCHED_LABEL)
        saved()
        assertFalse(state.history.first().watched)
        assertEquals(listOf("Watched $FIRST_CARD for 1", "Unwatched $FIRST_CARD for 1"), device.asked.snapshot())
    }

    @Test @Each("layouts") fun aChangeTheDeviceCannotStoreSaysSoWhereItWasPressed(surface: TestSurface) = app(surface) { device ->
        device.broken = true
        list(Screen.History)
        openHistoryMenu()
        tap(MARK_WATCHED_LABEL)
        until("the failure") { state.mutations.failed(watchedTarget(firstCard))?.kind == FailureKind.NoAnswer }
        clock.settle()
        frames(40)
        assertFalse(state.history.any { it.watched || it.entry.card.isFinished() })
        assertTrue(says(if (surface.television) "Could not mark $FIRST_CARD watched. Try again." else "Could not mark this title watched. Try again."), "$surface: ${labels()}")
        capture("local-history-failure")
        device.broken = false
        pressAgain()
        saved()
        assertTrue(state.history.first().watched)
        if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains(FIRST_CARD), "after Retry the remote is on ${focused()}")
    }

    private fun reopen(surface: TestSurface, store: CorrectionStore, check: RetryApp.() -> Unit) {
        val native = store.connection()
        try {
            RetryApp(surface, images, density = 1f).use { app ->
                app.controller.connection = null
                app.controller.local = app.clock.waitingFor(native)
                app.controller.accept(app.clock.act { app.controller.local!!.bootstrap(CorrectionStore.PROFILE) })
                app.clock.settle()
                app.check()
            }
        } finally { native.close() }
    }

    private fun RetryApp.continuesWith(episode: String) {
        list(Screen.Home, CorrectionStore.SHOW)
        assertTrue(says(episode), "$surface: ${labels()}")
        assertEquals(listOf(episode), state.home!!.rows.single { it.id == CONTINUE_ROW }.cards.map { "S1 E${it.identity.episode!!.episode}" })
    }

    @Test @Each("reopened") fun aMarkIsStillThereTheNextTimeTheAppOpens(surface: TestSurface) = CorrectionStore(1 to 400_000L).use { store ->
        reopen(surface, store) {
            continuesWith("S1 E1")
            openTitleMenu(CorrectionStore.SHOW)
            tap(MARK_WATCHED_LABEL)
            saved()
            continuesWith("S1 E2")
        }
        reopen(surface, store) {
            continuesWith("S1 E2")
            list(Screen.History, CorrectionStore.SHOW)
            openHistoryMenu(CorrectionStore.SHOW)
            tap(MARK_UNWATCHED_LABEL)
            saved()
        }
        reopen(surface, store) {
            continuesWith("S1 E1")
            list(Screen.History, CorrectionStore.SHOW)
            assertEquals(listOf(false to 0.0), state.history.map { it.watched to it.position })
        }
    }
}
