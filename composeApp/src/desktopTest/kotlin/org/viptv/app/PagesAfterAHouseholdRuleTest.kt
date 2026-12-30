package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.viptv.app.connection.ApprovedTitle
import org.viptv.app.connection.BlockedTitle
import org.viptv.app.connection.ParentTitlesState
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.state.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@RunWith(CaseRunner::class)
internal class PagesAfterAHouseholdRuleTest {
    class Page(val screen: Screen, val reads: (asked: String) -> Boolean, val titles: ApplicationState.() -> Int) { override fun toString() = screen.name }

    private fun browse(screen: Screen, type: String) =
        Page(screen, { ("/api/discover?" in it || "/browse?" in it) && "type=$type" in it }) { browseCards.size }

    private fun page(screen: Screen, path: String, titles: ApplicationState.() -> Int) = Page(screen, { it.startsWith("GET $path?") }, titles)

    private val live = page(Screen.Live, "/api/profiles/1/live/channels") { livePage?.channels.orEmpty().size }
    private val pages = listOf(live,
        page(Screen.Home, "/api/bootstrap") { home?.rows.orEmpty().sumOf { it.cards.size } },
        browse(Screen.Discover, "movie"), browse(Screen.Movies, "movie"), browse(Screen.Series, "series"), browse(Screen.Anime, "anime"),
        page(Screen.Library, "/api/profiles/1/library") { libraryPage?.cards.orEmpty().size },
        page(Screen.ContinueWatching, "/api/profiles/1/continue") { continueWatching?.cards.orEmpty().size },
        page(Screen.History, "/api/profiles/1/history") { history.size },
        page(Screen.Calendar, "/api/calendar") { calendarEntries.size },
        page(Screen.Search, "/api/search") { searchRows.sumOf { it.cards.size } })

    private fun titleRule(name: String, ask: String, answer: String, press: ApplicationController.() -> Unit) = LeftWrite(name, ask, mapOf(ask to answer), open = {
        navigate(Screen.Settings)
        mutable.value = state.value.copy(parentTitles = ParentTitlesState("1", "Viewer", loaded = true, blockedLoaded = true,
            approved = listOf(ApprovedTitle("movie-1", "movie")), blocked = listOf(BlockedTitle("movie-2", "movie"))))
    }, press = press)

    private val rules = listOf(
        titleRule("a title is blocked", "POST /api/profiles/1/blocked", """{"blocked":true}""") { blockParentTitle(firstCard) },
        titleRule("a title is unblocked", "POST /api/profiles/1/blocked", """{"blocked":false}""") { unblockParentTitle(state.value.parentTitles!!.blocked.single()) },
        titleRule("an approval is removed", "POST /api/profiles/1/approvals", """{"approved":false}""") { revokeParentTitle(state.value.parentTitles!!.approved.single()) },
        LeftWrite("the kids limits change", "PUT /api/profiles/1/kids", mapOf("PUT /api/profiles/1/kids" to Json.encodeToString(parentKids(true))),
            open = { navigate(Screen.Settings); refreshParentControls() }) { changeKidsPolicy("1", parentKids(true)) })

    class Case(val rule: LeftWrite, val page: Page) { override fun toString() = "$page after ${rule.by}" }
    private val cases = rules.flatMap { rule -> pages.map { Case(rule, it) } }

    private fun WriteViewer.go(page: Page) {
        controller.navigate(page.screen)
        if (page.screen == Screen.Search) controller.search("harbor")
        clock.pass(1.seconds)
    }

    // The calendar's answer is read off the clock.
    private fun WriteViewer.loads() =
        clock.act { clock.away { withContext(Dispatchers.Default) { withTimeoutOrNull(WAIT_TIMEOUT / 2) { controller.state.first { !it.busy } } } } }

    private fun WriteViewer.shows(page: Page) {
        loads()
        assertEquals(page.screen, state.screen)
        assertEquals(null, state.error)
        assertTrue(!state.busy, "the page is still loading")
        assertTrue(page.titles(state) > 0, "the page is empty and says nothing, asked ${server.asked.snapshot().takeLast(6)}")
    }

    @Test @Each("cases") fun aPageOpenedAfterARuleWasSavedHasItsTitles(case: Case) = WriteViewer(case.rule).use {
        it.press(); it.answer()
        assertEquals(emptyList(), it.problems(expected = 1))
        it.go(case.page)
        it.shows(case.page)
    }

    @Test @Each("cases") fun aPageOpenedWhileARuleIsSavedHasTheTitlesTheRuleAllows(case: Case) = WriteViewer(case.rule).use {
        it.press()
        it.go(case.page)
        val before = it.server.asked.snapshot().size
        it.answer()
        it.shows(case.page)
        assertTrue(it.server.asked.snapshot().drop(before).any(case.page.reads), "nothing was read after the rule was saved")
    }

    @Test fun liveTvIsNotAskedUnderTheRuleThatIsBeingReplaced() = rules.forEach { rule ->
        WriteViewer(rule).use {
            it.press()
            it.go(live)
            assertTrue(it.state.busy, "the page says that it is loading")
            assertEquals(emptyList(), it.server.asked.snapshot().filter(live.reads), rule.by)
            it.answer()
            it.shows(live)
        }
    }

    class Overtaken(private val name: String, val by: ApplicationController.() -> Unit) { override fun toString() = name }
    private val overtaken = listOf(
        Overtaken("the session's content was read again") { resetLiveRequests() },
        Overtaken("the sources changed") { mutable.value = state.value.copy(sourceIntegrations = SourceIntegrationSnapshot(revision = 9)) })

    private fun WriteViewer.liveOnItsWay(): CompletableDeferred<Unit> {
        val answer = CompletableDeferred<Unit>().also { server.hold = it }
        controller.navigate(Screen.Live); clock.settle()
        assertEquals(1, server.asked.snapshot().count(live.reads))
        return answer
    }

    private fun WriteViewer.arrive(answer: CompletableDeferred<Unit>) { server.hold = null; answer.complete(Unit); clock.settle() }

    @Test @Each("overtaken") fun anAnswerThatIsNoLongerWantedIsAskedForAgain(change: Overtaken) = WriteViewer(rules.first()).use {
        val answer = it.liveOnItsWay()
        change.by(it.controller)
        it.arrive(answer)
        it.shows(live)
        assertEquals(2, it.server.asked.snapshot().count(live.reads))
    }

    @Test fun anAnswerThatANewerReadReplacesIsNotAskedForAgain() = WriteViewer(rules.first()).use {
        val answer = it.liveOnItsWay()
        it.controller.reloadInBackground(); it.clock.settle()
        it.arrive(answer)
        it.shows(live)
        assertEquals(2, it.server.asked.snapshot().count(live.reads))
    }

    private fun ApplicationController.reloadInBackground() {
        mutate(MutationTarget(MutationKind.Addon, "add-ons")) { reloadLiveIfVisible() }
    }

    @Test fun anAnswerForAPageThatWasLeftIsNotAskedForAgain() = WriteViewer(rules.first()).use {
        val answer = it.liveOnItsWay()
        it.controller.resetLiveRequests()
        it.controller.navigate(Screen.Movies); it.clock.settle()
        it.arrive(answer)
        assertEquals(1, it.server.asked.snapshot().count(live.reads))
        assertEquals(Screen.Movies, it.state.screen)
    }
}
