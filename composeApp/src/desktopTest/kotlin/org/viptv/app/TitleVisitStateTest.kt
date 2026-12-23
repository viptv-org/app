package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.closePlayer
import org.viptv.app.state.navigateBack
import org.viptv.app.state.navigateForward
import org.viptv.app.state.open
import org.viptv.app.state.openDetailsFromPlayer
import org.viptv.app.state.updateState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import kotlin.test.*

@TestTimeout(seconds = 240)
class TitleVisitStateTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val show = testSeries("tt1", "Harbour")
    private val other = testSeries("tt2", "Lantern")
    private val watched = testSeries("tt3", "Meadow")
    private val alike = (1..14).map { testSeries("tt9$it", "Alike $it") }

    private fun loaded(title: Card): DetailSnapshot {
        val own = listOf(show, other, watched).firstOrNull { it.identity == title.identity } ?: title
        return DetailSnapshot(own, episodes = (1L..3L).flatMap { season ->
            testSeason(own, season, 14, if (own == watched && season == 3L) mapOf(2L to 0.4) else emptyMap())
        }, recommendations = alike)
    }

    private fun <T> onEveryLayout(visit: TitlePageViewer.() -> T): Map<String, T> =
        titlePageLayouts.associate { layout -> layout.name to TitlePageViewer(layout, ::loaded).use(visit) }
    private fun <T> everyLayout(value: T) = titlePageLayouts.associate { it.name to value }
    private val touchLayouts = titlePageLayouts.filterNot { it.television }

    @Test fun aSeasonPickedOnOneTitleStaysThere() {
        for (fade in listOf(true, false)) assertEquals(everyLayout(1L), onEveryLayout {
            act { open(show) }
            pick(show, 2)
            leave(show, fade)
            act { open(other) }
            shownSeason(other)
        }, "the first title has left the screen: $fade")
    }

    @Test fun aTitleOpenedAgainStartsOnItsFirstSeason() {
        for (fade in listOf(true, false)) assertEquals(everyLayout(1L), onEveryLayout {
            act { open(show) }
            pick(show, 2)
            leave(show, fade)
            act { open(show) }
            shownSeason(show)
        }, "the title has left the screen: $fade")
    }

    @Test fun aTitleOpenedAgainStartsOnTheSeasonBeingWatched() {
        assertEquals(everyLayout(3L), onEveryLayout {
            act { open(watched) }
            assertEquals(3, shownSeason(watched), "it opens on the season being watched")
            pick(watched, 1)
            leave(watched)
            act { open(watched) }
            shownSeason(watched)
        })
    }

    @Test fun backFromARelatedTitleReturnsToThePickAndTheScroll() {
        for (layout in titlePageLayouts) TitlePageViewer(layout, ::loaded).use { viewer ->
            viewer.act { open(show) }
            viewer.pick(show, 2)
            val top = viewer.pagePosition()
            if (layout.television) viewer.reachEpisodes() else viewer.scrollPage(700f)
            val left = viewer.pagePosition()
            assertNotEquals(top, left, "${layout.name}: the page scrolled")
            viewer.act { open(other) }
            assertEquals(1, viewer.shownSeason(other), "${layout.name}: the related title opens on its own season")
            assertEquals(top, viewer.pagePosition(), "${layout.name}: the related title opens at the top")
            viewer.act { navigateBack() }
            assertEquals(2, viewer.shownSeason(show), "${layout.name}: Back returns to the pick")
            assertEquals(left, viewer.pagePosition(), "${layout.name}: Back returns to where the page was")
        }
    }

    @Test fun theNextTitleOpensAtTheTop() {
        for (layout in titlePageLayouts) {
            val fresh = TitlePageViewer(layout, ::loaded).use { it.act { open(other) }; it.shownSeason(other); it.pagePosition() }
            TitlePageViewer(layout, ::loaded).use { viewer ->
                viewer.act { open(show) }
                viewer.shownSeason(show)
                if (layout.television) viewer.reachEpisodes() else viewer.scrollPage(700f)
                viewer.leave(show)
                viewer.act { open(other) }
                viewer.shownSeason(other)
                assertEquals(fresh, viewer.pagePosition(), "${layout.name}: the next title opens at the top")
            }
        }
    }

    @Test fun theSectionTabBelongsToItsTitle() = TitlePageViewer(titlePageLayouts.first(), ::loaded).use { viewer ->
        viewer.act { open(show) }
        viewer.shownSeason(show)
        viewer.click("More like this")
        assertTrue(viewer.showsRelated(alike.first()))
        viewer.act { open(other) }
        assertEquals(1, viewer.shownSeason(other), "the related title opens on its episodes")
        viewer.act { navigateBack() }
        assertTrue(viewer.showsRelated(alike.first()), "Back returns to the tab")
        viewer.leave(show)
        viewer.act { open(other) }
        assertEquals(1, viewer.shownSeason(other), "the next title opens on its episodes")
    }

    @Test fun theRelatedRowBelongsToItsTitle() {
        for (layout in touchLayouts) TitlePageViewer(layout, ::loaded).use { viewer ->
            fun reachRow() { if (layout.name == "phone") viewer.click("More like this") else viewer.scrollPage(20_000f) }
            viewer.act { open(show) }
            viewer.shownSeason(show)
            reachRow()
            val start = viewer.rowPosition()
            viewer.scrollRow(600f)
            val left = viewer.rowPosition()
            viewer.act { open(other) }
            viewer.until("the related title") { viewer.state.detail?.item?.identity == other.identity && !viewer.state.detailShell }
            reachRow()
            assertEquals(start, viewer.rowPosition(), "${layout.name}: the related title's row opens at its start")
            viewer.act { navigateBack() }
            assertEquals(left, viewer.rowPosition(), "${layout.name}: Back returns to the row's place")
        }
    }

    @Test fun onTvBackReturnsToTheRelatedTitleThatWasOpened() = TitlePageViewer(titlePageLayouts.last(), ::loaded).use { viewer ->
        viewer.act { open(show) }
        viewer.shownSeason(show)
        viewer.reachEpisodes()
        viewer.press(Key.DirectionDown)
        assertTrue(alike[0].title in viewer.steadyFocus(), "Down reaches the related titles: ${viewer.focused()}")
        repeat(3) { viewer.press(Key.DirectionRight) }
        assertTrue(alike[3].title in viewer.steadyFocus(), "Right moves along them: ${viewer.focused()}")
        val left = viewer.pagePosition()
        viewer.press(Key.Enter)
        viewer.until("the related title") { viewer.state.detail?.item?.identity == alike[3].identity }
        assertTrue("Play" in viewer.steadyFocus(), "a related title opens on Play: ${viewer.focused()}")
        viewer.act { navigateBack() }
        viewer.until("the first title") { viewer.state.detail?.item?.identity == show.identity }
        assertTrue(alike[3].title in viewer.steadyFocus(), "Back returns to the title that was opened: ${viewer.focused()}")
        assertEquals(left, viewer.pagePosition(), "Back returns to the row")
    }

    @Test fun onTvTheNextTitleOpensOnPlay() = TitlePageViewer(titlePageLayouts.last(), ::loaded).use { viewer ->
        viewer.act { open(show) }
        viewer.shownSeason(show)
        viewer.reachEpisodes()
        viewer.leave(show)
        viewer.act { open(other) }
        viewer.shownSeason(other)
        assertTrue("Play" in viewer.steadyFocus(), "the next title opens on Play: ${viewer.focused()}")
    }

    @Test fun thePageComesBackFromThePlayerAsItWas() {
        for (layout in titlePageLayouts) TitlePageViewer(layout, ::loaded).use { viewer ->
            viewer.act { open(show) }
            viewer.pick(show, 2)
            if (layout.television) viewer.reachEpisodes() else viewer.scrollPage(700f)
            val left = viewer.pagePosition()
            viewer.act { updateState { it.copy(screen = Screen.Player) } }
            viewer.until("the player") { viewer.state.screen == Screen.Player }
            viewer.act { closePlayer() }
            assertEquals(2, viewer.shownSeason(show), "${layout.name}: the player's Back returns to the pick")
            assertEquals(left, viewer.pagePosition(), "${layout.name}: the player's Back returns to where the page was")
        }
    }

    @Test fun aTitleReachedThroughItsSourcesIsANewVisit() {
        assertEquals(everyLayout(1L), onEveryLayout {
            act { open(show) }
            pick(show, 2)
            leave(show)
            act { updateState { it.copy(screen = Screen.Sources, sourceReturnScreen = Screen.Details, sourceTitle = show) } }
            until("the sources") { state.screen == Screen.Sources }
            act { navigateBack() }
            shownSeason(show)
        })
    }

    @Test fun moreLikeThisFromThePlayerLandsOnce() {
        for (layout in titlePageLayouts.filter { it.name == "phone" || it.television }) TitlePageViewer(layout, ::loaded).use { viewer ->
            fun play() {
                viewer.act { updateState { it.copy(screen = Screen.Player, sourceTitle = show) } }
                viewer.until("the player") { viewer.state.screen == Screen.Player }
            }
            viewer.act { open(show) }
            viewer.shownSeason(show)
            play()
            viewer.act { openDetailsFromPlayer(focusRelated = true) }
            assertTrue(viewer.showsRelated(alike.first()), "${layout.name}: the player opens the related titles")
            if (layout.television) viewer.press(Key.DirectionUp) else viewer.click("Episodes")
            viewer.shownSeason(show)
            val left = viewer.pagePosition()
            play()
            viewer.act { closePlayer() }
            assertEquals(1, viewer.shownSeason(show), "${layout.name}: the player's Back returns to the episodes")
            assertEquals(left, viewer.pagePosition(), "${layout.name}: the player's Back returns to where the page was")
        }
    }

    @Test fun forwardReturnsToTheVisit() {
        assertEquals(everyLayout(2L to 3L), onEveryLayout {
            act { open(show) }
            pick(show, 2)
            act { open(other) }
            pick(other, 3)
            act { navigateBack() }
            act { navigateBack() }
            act { navigateForward() }
            val first = shownSeason(show)
            act { navigateForward() }
            first to shownSeason(other)
        })
    }

    @Test fun titlesOutOfReachLeaveNothingBehind() {
        assertEquals(everyLayout(1), onEveryLayout {
            repeat(6) { round ->
                val title = if (round % 2 == 0) show else other
                act { open(title) }
                pick(title, 2)
                leave(title)
            }
            act { open(watched) }
            shownSeason(watched)
            savedTitlePages()
        })
    }

    private fun TitlePageViewer.reachEpisodes() {
        assertTrue("Play" in steadyFocus(), "the page opens on Play: ${focused()}")
        press(Key.DirectionDown)
        until("the episodes") { Regex("""\d-\d+""").containsMatchIn(focused()) }
    }
}
