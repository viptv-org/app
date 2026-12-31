package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.connection.AccountAccess
import org.viptv.app.state.*
import org.viptv.app.state.ReviewAction.*
import kotlin.test.*

class LineupReviewControllerTest {
    @Test fun onlyASavedAuthorizedLineupCanReadAndKeepAnUnselectedDraft() = ReviewFixture().use { fixture ->
        with(fixture) {
            val eligible = state
            val saved = settings
            val offered = catalog
            for (unsupported in listOf("{}", """{"gap_review":false}""")) {
                catalog = unsupported
                load()
                assertNull(state.liveOrganize.review)
            }
            catalog = offered
            for (ineligible in listOf(saved.replace("lineup\"", "combined\""), saved.replace("US_Combined", "Other"))) {
                settings = ineligible
                load()
                assertNull(state.liveOrganize.review)
            }
            settings = saved
            for (denied in listOf(eligible.copy(selectedProfile = null), eligible.copy(localMode = true),
                eligible.copy(accountAccess = AccountAccess("owner", true, manageIntegrations = false)))) {
                controller.mutable.value = denied
                load()
                assertNull(state.liveOrganize.review)
            }
            controller.mutable.value = eligible
            load()
            assertFalse(review.open)
            assertTrue(bodies.isEmpty())
            send(Open)
            assertEquals(3, review.snapshot?.gaps?.size)
            assertTrue(review.choices.isEmpty())
            send(Choose(214, "blue_1"))
            send(Choose(214, "green-2"))
            send(Choose(215, "green-2"))
            send(ShowAll)
            assertTrue(review.showAll)
            assertEquals(mapOf(214 to "green-2"), review.choices)
            send(Choose(214, "green-2"))
            assertTrue(review.choices.isEmpty())
            send(Close)
            assertNull(review.snapshot)
            assertFalse(review.open)
            assertEquals(listOf(ReviewPath), bodies.snapshot().map { it.first })
        }
    }

    @Test fun dismissedSupersededOrOutOfScopeReadsCannotReplaceAnotherReview() {
        ReviewFixture().use { fixture ->
            with(fixture) {
                load()
                val late = CompletableDeferred<Unit>()
                respondToReview = { late.await(); respond(gapsJson(Harbour)) }
                send(Open)
                send(Close)
                respondToReview = { respond(gapsJson(Orchard)) }
                send(Open)
                clock.act { late.complete(Unit) }
                assertEquals(215, review.snapshot?.gaps?.single()?.number)
            }
        }
        for (revoke in listOf<ApplicationState.() -> ApplicationState>(
            { copy(selectedProfile = "2") }, { copy(accountAccess = AccountAccess("owner", true, false)) },
            { copy(liveOrganize = liveOrganize.copy(settings = liveOrganize.settings.copy(mode = "combined"))) },
            { copy(localMode = true) }, { copy(policyRefreshNeeded = true) },
        )) ReviewFixture().use { fixture ->
            with(fixture) {
                val late = CompletableDeferred<Unit>()
                respondToReview = { late.await(); respond(gapsJson(Harbour)) }
                load()
                send(Open)
                clock.act { controller.updateState { it.revoke() } }
                assertNull(state.liveOrganize.review)
                clock.act { late.complete(Unit) }
                assertNull(state.liveOrganize.review)
            }
        }
    }
}
