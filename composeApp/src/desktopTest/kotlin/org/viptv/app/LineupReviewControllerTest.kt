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

    @Test fun retryableRefusalKeepsTheDraftButStaleOrUnknownWritesRetireItAndUndo() {
        for ((status, problem) in listOf(
            HttpStatusCode.Conflict to ReviewProblem.Changed,
            HttpStatusCode.RequestTimeout to ReviewProblem.Uncertain,
            HttpStatusCode.BadGateway to ReviewProblem.Uncertain,
            HttpStatusCode.OK to ReviewProblem.Uncertain,
        )) ReviewFixture().use { fixture ->
            with(fixture) {
                load()
                respondToReview = { respond("{}", HttpStatusCode.BadGateway) }
                send(Open)
                assertEquals(ReviewProblem.Read, review.problem)
                respondToReview = { path -> if (path == ReviewPath) respond(gapsJson(Harbour)) else respond("{}", HttpStatusCode.BadRequest) }
                send(Refresh)
                send(Choose(214, "blue_1"))
                send(Add)
                assertEquals(ReviewProblem.Add, review.problem)
                assertEquals(mapOf(214 to "blue_1"), review.choices)
                val previous = review
                respondToReview = { path -> if (path == ReviewPath) respond(gapsJson(Harbour)) else respond("""{"added":2,"undo":"batch"}""", status) }
                send(Add)
                assertEquals(problem, review.problem)
                assertNull(review.snapshot)
                assertFalse(review.canUndo)
                assertTrue(review.choices.isEmpty())
                send(Add)
                send(Refresh)
                send(Add, previous)
                send(Add)
                send(Undo)
                assertEquals(2, bodies.snapshot().count { it.first.endsWith("/apply") })
                assertEquals(3, bodies.snapshot().count { it.first == ReviewPath })
                assertTrue(review.choices.isEmpty())
                assertNull(review.problem)
            }
        }
    }

    @Test fun aConfirmedSaveSurvivesABrokenReadAndAnInvalidatedUndoCanNeverBeReplayed() = ReviewFixture().use { fixture ->
        with(fixture) {
            load()
            send(Open)
            send(Choose(214, "blue_1"))
            respondToReview = { path ->
                when (path) {
                    "$ReviewPath/apply" -> respond("""{"added":1,"undo":"once"}""")
                    "$ReviewPath/undo" -> respond("{}", HttpStatusCode.Conflict)
                    else -> respond("{}")
                }
            }
            send(Add)
            assertEquals(ReviewProblem.Read, review.problem)
            assertTrue(review.canUndo)
            send(Undo)
            assertEquals(ReviewProblem.InvalidUndo, review.problem)
            assertFalse(review.canUndo)
            send(Undo)
            assertEquals(1, bodies.snapshot().count { it.first.endsWith("/undo") })
        }
    }

    @Test fun aReplyAfterClosingReportsOnlyInTheSameOrganizerAndCannotRestoreTheDraft() {
        for (success in listOf(false, true)) ReviewFixture().use { fixture ->
            with(fixture) {
                val pending = CompletableDeferred<Unit>()
                load()
                send(Open)
                send(Choose(214, "blue_1"))
                respondToReview = {
                    pending.await()
                    if (success) respond("""{"added":1,"undo":"added"}""") else respond("{}", HttpStatusCode.BadRequest)
                }
                send(Add)
                send(Close)
                assertEquals(ReviewWrite.Add, review.saving)
                assertTrue(review.choices.isEmpty())
                send(Open)
                clock.act { pending.complete(Unit) }
                assertFalse(review.open)
                assertNull(review.snapshot)
                assertFalse(state.liveOrganize.busy)
                assertEquals(success, review.canUndo)
                if (success) assertEquals("Added 1 channel.", state.liveOrganize.notice)
                else assertEquals("Could not add channels. Try again.", state.liveOrganize.error)
                assertEquals(2, bodies.size)
            }
        }
    }

    @Test fun anOldConnectionCannotCommitAResultOrPublishItsUndo() = ReviewFixture().use { fixture ->
        with(fixture) {
            load()
            send(Open)
            send(Choose(214, "green-2"))
            val pending = CompletableDeferred<Unit>()
            respondToReview = { pending.await(); respond("""{"added":1,"undo":"old"}""") }
            send(Add)
            clock.act { controller.connection = null }
            assertNull(state.liveOrganize.review)
            assertFalse(state.liveOrganize.busy)
            clock.act { pending.complete(Unit) }
            assertNull(state.liveOrganize.review)
            assertNull(state.liveOrganize.notice)
            assertTrue(directories.isEmpty())
        }
    }

    @Test fun forbiddenAndUnavailableClearAllActionsAndExpiryLeavesTheOrganizer() {
        for ((status, problem) in listOf(HttpStatusCode.Forbidden to ReviewProblem.Forbidden,
            HttpStatusCode.NotFound to ReviewProblem.Unavailable)) ReviewFixture().use { fixture ->
            with(fixture) {
                load()
                send(Open)
                send(Choose(214, "blue_1"))
                respondToReview = { respond("{}", status) }
                send(Add)
                assertEquals(problem, review.problem)
                assertNull(review.snapshot)
                assertTrue(review.choices.isEmpty())
                send(Refresh)
                send(Add)
                assertEquals(2, bodies.size)
                send(Close)
                assertNull(state.liveOrganize.review)
            }
        }
        ReviewFixture().use { fixture ->
            with(fixture) {
                load()
                respondToReview = { respond("{}", HttpStatusCode.Unauthorized) }
                send(Open)
                assertNull(state.liveOrganize.review)
                assertNull(state.selectedProfile)
                assertEquals("Session expired. Sign in again.", state.error)
            }
        }
    }

    @Test fun switchingToTheSavedPresetRechecksOnlyServersThatReportReviewSupport() {
        for (support in listOf(false, true)) ReviewFixture().use { fixture ->
            with(fixture) {
                val active = settings
                settings = active.replace("lineup\"", "combined\"")
                catalog = if (support) """{"gap_review":false}""" else "{}"
                load()
                assertNull(state.liveOrganize.review)
                settings = active
                catalog = """{"gap_review":true}"""
                clock.act { controller.updateLiveViewSettings(mode = "lineup") }
                assertEquals(support, state.liveOrganize.review != null)
                assertEquals(if (support) 2 else 1, lineupReads.size)
                assertTrue(bodies.isEmpty())
            }
        }
    }

    @Test fun aCloseIssuedWhileLoadingStillClosesThatVisitIfTheAnswerWinsTheRace() = ReviewFixture().use { fixture ->
        with(fixture) {
            val late = CompletableDeferred<Unit>()
            respondToReview = { late.await(); respond(gapsJson(Harbour)) }
            load()
            send(Open)
            val opening = review
            clock.act { late.complete(Unit) }
            assertNotNull(review.snapshot)
            send(Close, opening)
            assertFalse(review.open)
            send(Open)
            send(Close, opening)
            assertTrue(review.open)
        }
    }

    @Test fun theOrganizerDoesNotCarryACompletedReviewNoticeToAnotherProfile() = ReviewFixture().use { fixture ->
        with(fixture) {
            load()
            send(Open)
            send(Choose(214, "blue_1"))
            val pending = CompletableDeferred<Unit>()
            respondToReview = { pending.await(); respond("""{"added":1,"undo":"first"}""") }
            send(Add)
            send(Close)
            clock.act { pending.complete(Unit) }
            assertEquals("Added 1 channel.", state.liveOrganize.notice)
            clock.act { controller.updateState { it.copy(selectedProfile = "2") } }
            assertNull(state.liveOrganize.review)
            assertNull(state.liveOrganize.notice)
        }
    }

    @Test fun undoRefreshesAgainEvenIfThePreviousDirectoryHasNotAnswered() = ReviewFixture().use { fixture ->
        with(fixture) {
            val slow = CompletableDeferred<Unit>()
            beforeDirectory = { if (directories.size == 1) slow.await() }
            load()
            send(Open)
            send(Choose(214, "blue_1"))
            respondToReview = { path ->
                when (path) {
                    "$ReviewPath/apply" -> respond("""{"added":1,"undo":"first"}""")
                    "$ReviewPath/undo" -> respond("""{"removed":1}""")
                    else -> respond(gapsJson())
                }
            }
            send(Add)
            assertEquals(1, directories.size)
            send(Undo)
            clock.act { slow.complete(Unit) }
            assertEquals(2, directories.size)
            assertEquals("local", state.liveQuery.group_id)
        }
    }

    @Test fun aBusyReadAfterEachSuccessfulWriteKeepsItsResultAndRetriesOnlyTheRead() = ReviewFixture().use { fixture ->
        with(fixture) {
            load()
            send(Open)
            send(Choose(214, "blue_1"))
            respondToReview = { path ->
                when (path) {
                    "$ReviewPath/apply" -> respond("""{"added":1,"undo":"current"}""")
                    "$ReviewPath/undo" -> respond("""{"removed":1}""")
                    else -> respond("{}", HttpStatusCode.Conflict)
                }
            }
            send(Add)
            assertEquals(ReviewProblem.Read, review.problem)
            assertEquals("Added 1 channel.", review.result)
            assertTrue(review.canUndo)
            send(Refresh)
            assertTrue(review.canUndo)
            send(Undo)
            assertEquals(ReviewProblem.Read, review.problem)
            assertEquals("Removed 1 channel.", review.result)
            assertFalse(review.canUndo)
            respondToReview = { respond(gapsJson(Harbour)) }
            send(Refresh)
            assertNull(review.problem)
            assertEquals("Removed 1 channel.", review.result)
            assertEquals(listOf("$ReviewPath/apply", "$ReviewPath/undo"),
                bodies.snapshot().map { it.first }.filterNot { it == ReviewPath })
        }
    }

    @Test fun backFromSettingsReloadsTheFilteredGuideAfterBothAddAndUndo() = ReviewFixture().use { fixture ->
        with(fixture) {
            val query = state.liveQuery
            clock.act { controller.refreshLive() }
            assertEquals(1, directories.size)
            load()
            respondToReview = { path ->
                when (path) {
                    "$ReviewPath/apply" -> respond("""{"added":1,"undo":"from_settings"}""")
                    "$ReviewPath/undo" -> respond("""{"removed":1}""")
                    else -> respond(gapsJson(Harbour))
                }
            }
            for (action in listOf(Add, Undo)) {
                clock.act {
                    controller.updateState { it.copy(screen = Screen.Settings, navBack = listOf(it.captureBackEntry(Screen.Live))) }
                }
                send(Open)
                if (action == Add) send(Choose(214, "blue_1"))
                send(action)
                send(Close)
                assertEquals(Screen.Settings, state.screen)
                clock.act { controller.navigateBack() }
                assertEquals(Screen.Live, state.screen)
                assertEquals(if (action == Add) 2 else 3, directories.size)
                assertEquals(query, state.liveQuery)
                assertTrue(state.liveFavoritesOnly)
                assertEquals(setOf("unchanged"), state.liveFavorites)
            }
        }
    }
}
