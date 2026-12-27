package org.viptv.app

import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.NOTICE_UNDO_LABEL
import org.viptv.app.connection.LocalConnection
import org.viptv.app.features.continuewatching.REMOVE_CONTINUE_LABEL
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.REMOVED_FROM_CONTINUE
import org.viptv.app.state.Screen
import org.viptv.app.state.continueTarget
import org.viptv.app.state.removeFromContinueWatching
import org.viptv.app.state.undoRemoval
import org.viptv.app.state.undoTarget
import org.viptv.engine.wire.Card
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class LocalContinueRemovalTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = settingsLayouts

    private class Device(app: RetryApp, fixture: LocalSetupFixture) : LocalConnection by app.clock.waitingFor(fixture.native) {
        private val server = app.server
        val asked = EngineRequests<String>()
        var broken = false

        override suspend fun refreshHome(profile: String) = server.home()
        override suspend fun continuation(profile: String, offset: Int, limit: Int) = null
        override suspend fun removeFromContinueWatching(profile: String, card: Card) = change("remove", profile, card) { server.gone = setOf(card.identity.id) }
        override suspend fun returnToContinueWatching(profile: String, card: Card) = change("return", profile, card) { server.gone = emptySet() }

        private fun change(what: String, profile: String, card: Card, change: () -> Unit) {
            asked += "$what ${card.title} for $profile"
            check(!broken) { "the store is closed" }
            change()
        }
    }

    private fun app(surface: TestSurface = Surfaces.phone, check: RetryApp.(Device) -> Unit) {
        val fixture = LocalSetupFixture()
        RetryApp(surface, images, RetryServer().apply { continueRow = true }, density = 1f).use { app ->
            try {
                val device = Device(app, fixture)
                app.controller.connection = null
                app.controller.local = device
                app.controller.mutable.value = app.state.copy(localMode = true)
                app.list(Screen.Home)
                app.check(device)
            } finally { fixture.close(app.controller) }
        }
    }

    private val RetryApp.shelf get() = assertNotNull(state.home).rows.single { it.id == CONTINUE_ROW }.cards

    @Test @Each("layouts") fun aTitleLeavesHomeWithoutAnAccountAndComesBackWithUndo(surface: TestSurface) = app(surface) { device ->
        val before = shelf
        removeFirstCard(REMOVE_CONTINUE_LABEL)
        assertEquals(listOf("remove $FIRST_CARD for 1"), device.asked.snapshot())
        assertEquals(before.drop(1), shelf)
        assertEquals(REMOVED_FROM_CONTINUE, state.notice?.text)
        tap(NOTICE_UNDO_LABEL)
        until("the title") { control(FIRST_CARD) != null && state.mutations.entries.isEmpty() }
        assertEquals(listOf("remove $FIRST_CARD for 1", "return $FIRST_CARD for 1"), device.asked.snapshot())
        assertEquals(before, shelf)
        assertNull(state.notice)
    }

    @Test fun aRemovalTheDeviceCannotSavePutsTheTitleBackAndSaysSo() = app { device ->
        val before = shelf
        device.broken = true
        controller.removeFromContinueWatching(before.first())
        assertEquals(before.drop(1), shelf)
        until("the failure") { state.mutations.failure(continueTarget(before.first())) != null }
        assertEquals("Could not remove this title from Continue Watching. Try again.", state.mutations.failure(continueTarget(before.first())))
        assertEquals(before, shelf)
        assertNull(state.continueUndo)
    }

    @Test fun anUndoTheDeviceCannotSaveTakesTheTitleOffAgain() = app { device ->
        val before = shelf
        controller.removeFromContinueWatching(before.first())
        until("the removal") { state.mutations.entries.isEmpty() }
        device.broken = true
        controller.undoRemoval()
        assertEquals(before, shelf)
        val undo = undoTarget(CONTINUE_ROW, before.first())
        until("the failure") { state.mutations.failure(undo) != null }
        assertEquals("Could not put this title back in Continue Watching. Try again.", state.mutations.failure(undo))
        assertEquals(before.drop(1), shelf)
    }
}
