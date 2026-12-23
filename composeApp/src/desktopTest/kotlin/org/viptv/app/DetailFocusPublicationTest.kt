package org.viptv.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.viptv.app.connection.DetailFocus
import org.viptv.app.connection.LocalConnection
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.openDetailsFromPlayer
import org.viptv.app.state.retryDetails
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class DetailFocusPublicationTest {
    private val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private val related = Card(MediaIdentity("tt2", "movie", emptyList()), provider_id = "addon:1", title = "Related", badges = emptyList())

    private class Harness(val controller: ApplicationController, private val scope: CoroutineScope, private val fixture: LocalSetupFixture) : AutoCloseable {
        val drawn = mutableListOf<DetailFocus?>()
        private val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            controller.state.collect { state -> if (state.screen == Screen.Details && state.detail != null) drawn += state.detailFocus }
        }
        val screen get() = controller.state.value.screen
        override fun close() { collector.cancel(); scope.cancel(); fixture.close(controller) }
    }

    private fun harness(clock: TestCoroutineScheduler, read: suspend () -> DetailSnapshot): Harness {
        val fixture = LocalSetupFixture()
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int) = read()
            override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = read()
        }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(clock))
        val controller = fixture.controller(scope) { device }
        controller.local = device
        return Harness(controller, scope, fixture)
    }

    private fun Harness.play(focusRelated: Boolean) {
        controller.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "1", localMode = true,
            sourceTitle = show, detail = null, playback = PlaybackInput("play-1", "https://media.example/show.mp4", profileId = "1"))
        controller.openDetailsFromPlayer(focusRelated = focusRelated)
    }

    private fun DetailSnapshot.recommendsRelated() = copy(recommendations = listOf(related))

    @Test fun thePlayerLandsOnTheRelatedTitlesWhileTheDetailIsStillLoading() {
        val clock = TestCoroutineScheduler()
        harness(clock) { DetailSnapshot(show, episodes = emptyList()).recommendsRelated() }.use { app ->
            app.play(focusRelated = true)
            clock.runCurrent()
            assertEquals(DetailFocus(related = true), app.controller.state.value.detailFocus, "the loading page already asks for the related row")
            clock.advanceUntilIdle()
            assertEquals(Screen.Details, app.screen)
            assertEquals(listOf<DetailFocus?>(DetailFocus(related = true)), app.drawn.distinct(), "no published page moves the viewer off the related row")
        }
    }

    @Test fun aRetryAfterAFailedReadKeepsTheRelatedFocusThePlayerAskedFor() {
        val clock = TestCoroutineScheduler()
        var failures = 1
        harness(clock) {
            if (failures-- > 0) throw IllegalStateException("the detail read failed")
            DetailSnapshot(show, episodes = emptyList()).recommendsRelated()
        }.use { app ->
            app.play(focusRelated = true)
            clock.advanceUntilIdle()
            assertEquals(Screen.Details, app.screen)
            assertNotNull(app.controller.state.value.error, "the first read failed")
            assertEquals(DetailFocus(related = true), app.controller.state.value.detailFocus, "the failure keeps the player's focus")
            app.controller.retryDetails()
            clock.advanceUntilIdle()
            assertNull(app.controller.state.value.error)
            assertEquals(listOf<DetailFocus?>(DetailFocus(related = true)), app.drawn.distinct(), "the retried read keeps the related row too")
        }
    }
}
