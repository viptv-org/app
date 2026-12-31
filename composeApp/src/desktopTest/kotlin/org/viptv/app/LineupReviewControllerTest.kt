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

    @Test fun onlyTheLatestCommittedAdditionCanBeUndoneWithoutChangingGuideFilters() = ReviewFixture().use { fixture ->
        with(fixture) {
            var added = 0
            val gate = CompletableDeferred<Unit>()
            val second = Harbour.replace("214", "217").replace("blue_1", "b2").replace("green-2", "g2")
            respondToReview = { path ->
                when (path) {
                    "$ReviewPath/apply" -> {
                        gate.await()
                        respond("""{"added":1,"undo":"undo_${++added}"}""")
                    }
                    "$ReviewPath/undo" -> {
                        added--
                        respond("""{"removed":1}""")
                    }
                    else -> respond(when (added) {
                        0 -> gapsJson(Harbour, second)
                        1 -> gapsJson(second)
                        else -> gapsJson()
                    })
                }
            }
            val query = state.liveQuery
            load()
            send(Open)
            send(Add)
            send(Choose(214, "green-2"))
            val chosen = review
            send(Add)
            assertEquals(ReviewWrite.Add, review.saving)
            send(Add)
            send(Choose(214, "blue_1"))
            send(Add, chosen)
            assertEquals(mapOf(214 to "green-2"), review.choices)
            clock.act { gate.complete(Unit) }
            assertTrue(review.choices.isEmpty())
            assertEquals(1, review.addition?.added)
            assertTrue(review.canUndo)
            send(Choose(217, "b2"))
            assertFalse(review.canUndo)
            send(Undo)
            send(Choose(217, "b2"))
            assertTrue(review.canUndo)
            send(Choose(217, "g2"))
            send(Add)
            assertTrue(review.snapshot!!.gaps.isEmpty())
            send(Close)
            send(Open)
            assertTrue(review.canUndo)
            send(Undo)
            assertEquals(1, review.removed)
            assertFalse(review.canUndo)
            assertEquals(217, review.snapshot!!.gaps.single().number)
            send(Undo)
            assertEquals(1, added)
            val writes = bodies.snapshot().filter { it.first != ReviewPath }
            assertEquals(listOf("$ReviewPath/apply", "$ReviewPath/apply", "$ReviewPath/undo"), writes.map { it.first })
            assertEquals("""{"lineup_id":"US_Combined","undo":"undo_2"}""", writes.last().second)
            assertEquals(3, directories.size)
            assertTrue(directories.all { "connection_id=example" in it && "group_id=local" in it && "search=Harbour" in it })
            assertEquals(query, state.liveQuery)
            assertTrue(state.liveFavoritesOnly)
            assertEquals(setOf("unchanged"), state.liveFavorites)
        }
    }

    @Test fun theLimitStillAllowsReplacingOrClearingAnyOfTheFiftyChoices() = ReviewFixture().use { fixture ->
        with(fixture) {
            val groups = (1..463).map { n -> Harbour.replace("214", "$n").replace("blue_1", "b$n").replace("green-2", "g$n") }
            respondToReview = { respond(gapsJson(*groups.toTypedArray())) }
            load()
            send(Open)
            for (n in 1..51) send(Choose(n, "b$n"))
            assertEquals(50, review.choices.size)
            assertNull(review.choices[51])
            send(Choose(1, "g1"))
            assertEquals("g1", review.choices[1])
            send(Choose(1, "g1"))
            send(Choose(463, "b463"))
            assertEquals("b463", review.choices[463])
            assertEquals(50, review.choices.size)
            assertEquals(1, bodies.size)
        }
    }
}
