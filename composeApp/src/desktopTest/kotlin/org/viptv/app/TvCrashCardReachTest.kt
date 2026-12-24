package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.Screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(600)
class TvCrashCardReachTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val send = "crash-report-send"
    private val noHero = PreviewData.home.copy(hero = null)

    private fun atEveryTextSize(start: TvCornerScene.() -> Unit, test: TvCornerScene.() -> Unit) {
        val failures = listOf(1f, 2f).mapNotNull { textScale ->
            runCatching {
                TvCornerScene(deterministicImages, textScale, density = 1f).use { scene ->
                    start(scene)
                    test(scene)
                }
            }.exceptionOrNull()?.let { "text $textScale: ${it.message}" }
        }
        assertEquals(emptyList(), failures)
    }

    private fun TvCornerScene.crashArrives() {
        val before = focusedName()
        crash(true)
        until("the crash card") { bounds("crash-report-prompt") != null }
        frames(20)
        assertEquals(before, focusedName(), "the crash card arrives without taking focus")
    }

    private fun TvCornerScene.updateArrives() {
        anotherUpdate()
        until("the update card to take focus") { focusedLabel().contains("Update") }
        assertNotNull(bounds("crash-report-prompt"), "the crash card stays up below the update card")
    }

    private fun TvCornerScene.goesTo(card: String, key: Key, why: String) {
        go(key)
        assertEquals(card, focusedTag() ?: focusedName(), why)
    }

    private fun TvCornerScene.throughTheCardAndTheHeader() {
        val page = focusedName()
        goesTo(send, Key.DirectionUp, "Up from $page reaches Send report")
        assertEquals("Home", go(Key.DirectionUp), "Up from the card reaches the header")
        assertEquals("Home", go(Key.DirectionUp), "Up from the header stays there")
        goesTo(send, Key.DirectionDown, "Down from the header reaches the card")
        assertEquals(page, go(Key.DirectionDown), "Down from the card returns to $page")
    }

    private fun TvCornerScene.closesOnlyTheCard(page: String) {
        val on = screen
        assertEquals(send, focusedTag(), "the card has focus")
        press(Key.Back)
        assertNull(bounds("crash-report-prompt"), "Back closes the crash card")
        until("focus back on $page") { focusedName() == page }
        frames(20)
        assertEquals(page, focusedName(), "focus stays on $page")
        assertEquals(on, screen, "Back on the card stays on $on")
    }

    private fun TvCornerScene.reachesAndCloses() {
        val page = focusedName()
        throughTheCardAndTheHeader()
        goesTo(send, Key.DirectionUp, "Up from $page reaches the card again")
        closesOnlyTheCard(page)
    }

    @Test fun everyHeroButtonReachesTheCard() = atEveryTextSize({ open() }) {
        val buttons = listOf(focusedName()) + toTheEnd(Key.DirectionRight)
        assertEquals(3, buttons.size, "hero buttons: $buttons")
        buttons.reversed().forEachIndexed { index, button ->
            if (index > 0) go(Key.DirectionLeft)
            assertEquals(button, focusedName())
            crashArrives()
            reachesAndCloses()
        }
    }

    @Test fun rightReachesNoWhichClosesTheCard() = atEveryTextSize({ open() }) {
        go(Key.DirectionRight)
        val page = focusedName()
        crashArrives()
        go(Key.DirectionUp)
        goesTo("crash-report-dismiss", Key.DirectionRight, "Right reaches No")
        goesTo("crash-report-dismiss", Key.DirectionRight, "Right from No stays in the card")
        goesTo(send, Key.DirectionLeft, "Left returns to Send report")
        goesTo(send, Key.DirectionLeft, "Left from Send report stays in the card")
        go(Key.DirectionRight)
        assertEquals(page, go(Key.DirectionDown), "Down from No returns to $page")
        go(Key.DirectionUp)
        go(Key.DirectionRight)
        press(Key.Enter)
        assertNull(bounds("crash-report-prompt"), "No closes the card")
        until("focus back on $page") { focusedName() == page }
        assertEquals(Screen.Home, screen)
    }

    @Test fun aShelfUnderAHeroReachesTheCardThroughTheHero() = atEveryTextSize({ open() }) {
        val hero = focusedName()
        go(Key.DirectionDown)
        go(Key.DirectionRight)
        val card = focusedName()
        crashArrives()
        assertEquals(hero, go(Key.DirectionUp), "Up from the first shelf still reaches the hero")
        reachesAndCloses()
        assertEquals(card, go(Key.DirectionDown), "the shelf keeps its card")
    }

    @Test fun aShelfWithNothingAboveItReachesTheCard() = atEveryTextSize({ open(home = noHero) }) {
        crashArrives()
        reachesAndCloses()
        go(Key.DirectionRight)
        go(Key.DirectionRight)
        crashArrives()
        reachesAndCloses()
        go(Key.DirectionDown)
        toTheEnd(Key.DirectionRight)
        crashArrives()
        go(Key.DirectionUp)
        assertTrue(focusedTag() != send, "Up from the second shelf reaches the first shelf")
        reachesAndCloses()
    }

    @Test fun downFromTheHeaderReachesTheCardFromAnyTab() = atEveryTextSize({ open() }) {
        val page = focusedName()
        crashArrives()
        go(Key.DirectionUp)
        listOf(null, Key.DirectionLeft, Key.DirectionRight).forEach { end ->
            assertEquals("Home", go(Key.DirectionUp), "Up from the card reaches the selected tab")
            if (end != null) assertTrue(toTheEnd(end).isNotEmpty(), "$end walks along the header")
            goesTo(send, Key.DirectionDown, "Down from ${focusedName()} reaches the card")
        }
        assertEquals(page, go(Key.DirectionDown), "Down from the card reaches the page")
        go(Key.DirectionUp)
        closesOnlyTheCard(page)
    }

    @Test fun everySettingsSectionReachesTheCard() = atEveryTextSize({ open(Screen.Settings) }) {
        go(Key.DirectionLeft)
        toTheEnd(Key.DirectionUp)
        val sections = listOf(focusedName()) + toTheEnd(Key.DirectionDown)
        toTheEnd(Key.DirectionUp)
        val failures = mutableListOf<String>()
        sections.forEachIndexed { index, section ->
            if (index > 0) assertEquals(section, go(Key.DirectionDown), "the rail walks to $section")
            if (section in listOf("Switch profile", "Change server", "Sign out")) return@forEachIndexed
            go(Key.Enter)
            go(Key.DirectionRight)
            if (focusedName() !in sections) runCatching {
                toTheEnd(Key.DirectionDown)
                val up = listOf(focusedName()) + toTheEnd(Key.DirectionUp)
                toTheEnd(Key.DirectionDown)
                crashArrives()
                assertEquals(up, listOf(focusedName()) + up.drop(1).map { go(Key.DirectionUp) }, "Up walks the page as it does without the card")
                goesTo(send, Key.DirectionUp, "Up from ${up.last()} reaches the card")
                goesTo(send, Key.DirectionUp, "Settings has no header above the card")
                assertEquals(up.last(), go(Key.DirectionDown), "Down from the card returns to the page")
                go(Key.DirectionUp)
                closesOnlyTheCard(up.last())
            }.onFailure { failures += "$section: ${it.message}" }
            crash(false)
            frames(20)
            repeat(6) { if (focusedName() !in sections) go(Key.DirectionLeft) }
            repeat(sections.size) {
                if (focusedName() != section) go(if (sections.indexOf(focusedName()) < index) Key.DirectionDown else Key.DirectionUp)
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test fun theSettingsRailReachesTheCard() = atEveryTextSize({ open(Screen.Settings) }) {
        go(Key.DirectionLeft)
        val up = toTheEnd(Key.DirectionUp)
        go(Key.DirectionDown)
        crashArrives()
        val top = go(Key.DirectionUp)
        if (up.isNotEmpty()) assertEquals(up.last(), top)
        goesTo(send, Key.DirectionUp, "Up from $top reaches the card")
        assertEquals(top, go(Key.DirectionDown), "Down from the card returns to $top")
        go(Key.DirectionUp)
        closesOnlyTheCard(top)
    }

    private fun TvCornerScene.closesTheCrashCardFirst() {
        val page = focusedName()
        crashArrives()
        updateArrives()
        goesTo(send, Key.DirectionDown, "Down from the update card reaches the crash card")
        goesTo(send, Key.DirectionDown, "Down from the lower card stays there")
        go(Key.DirectionUp)
        assertTrue(focusedLabel().contains("Update"), "Up returns to the update card")
        go(Key.DirectionDown)
        press(Key.Back)
        assertNull(bounds("crash-report-prompt"), "Back closes the crash card")
        until("focus on the update card") { focusedLabel().contains("Update") }
        press(Key.Back)
        assertNull(bounds("app-update-prompt"), "Back closes the update card")
        until("focus back on $page") { focusedName() == page }
    }

    private fun TvCornerScene.closesTheUpdateCardFirst() {
        val page = focusedName()
        crashArrives()
        updateArrives()
        press(Key.Back)
        assertNull(bounds("app-update-prompt"), "Back closes the update card")
        until("focus on the crash card left behind") { focusedTag() == send }
        assertEquals(page, go(Key.DirectionDown), "Down from the card left behind returns to $page")
        updateArrives()
        press(Key.Back)
        until("focus on the crash card left behind") { focusedTag() == send }
        closesOnlyTheCard(page)
    }

    private fun TvCornerScene.closesEitherCardFirst() {
        closesTheCrashCardFirst()
        closesTheUpdateCardFirst()
    }

    @Test fun withTheUpdateCardOverHome() = atEveryTextSize({ open() }) {
        go(Key.DirectionRight)
        closesEitherCardFirst()
        go(Key.DirectionDown)
        go(Key.DirectionRight)
        closesEitherCardFirst()
    }

    @Test fun withTheUpdateCardOverSettings() = atEveryTextSize({ open(Screen.Settings) }) {
        closesEitherCardFirst()
        go(Key.DirectionLeft)
        go(Key.DirectionDown)
        closesEitherCardFirst()
    }

    @Test fun anUpdateCardThatArrivesOverTheFocusedCrashCardReturnsToThePage() = atEveryTextSize({ open() }) {
        val page = go(Key.DirectionRight)
        crashArrives()
        goesTo(send, Key.DirectionUp, "Up reaches the card")
        updateArrives()
        press(Key.Back)
        until("focus on the crash card") { focusedTag() == send }
        closesOnlyTheCard(page)
    }

    @Test fun retryLiesAboveTheCardAndTheHeaderOnHome() = atEveryTextSize({ open() }) {
        val page = focusedName()
        crashArrives()
        outage(true)
        goesTo(send, Key.DirectionUp, "Up from $page reaches the card")
        assertEquals("Home", go(Key.DirectionUp), "Up from the card reaches the header")
        assertEquals("Retry", go(Key.DirectionUp), "Up from the header reaches Retry")
        assertEquals("Retry", go(Key.DirectionUp), "Up from Retry stays there")
        assertEquals("Home", go(Key.DirectionDown), "Down from Retry reaches the header")
        goesTo(send, Key.DirectionDown, "Down from the header reaches the card")
        assertEquals(page, go(Key.DirectionDown), "Down from the card returns to $page")
        go(Key.DirectionUp)
        closesOnlyTheCard(page)
    }

    @Test fun retrySitsAboveTheCardInSettings() = atEveryTextSize({ open(Screen.Settings) }) {
        toTheEnd(Key.DirectionUp)
        crashArrives()
        outage(true)
        goesTo(send, Key.DirectionUp, "Up reaches the card")
        go(Key.DirectionUp)
        assertTrue(focusedLabel().contains("Retry"), "Up from the card reaches Retry, focused ${focusedLabel()}")
        goesTo(send, Key.DirectionDown, "Down from Retry returns to the card")
    }

    @Test fun theBannerAndTheCardShareNoSpace() = atEveryTextSize({ open() }) {
        crashArrives()
        val alone = requireNotNull(bounds("crash-report-prompt"))
        outage(true)
        val banner = requireNotNull(bounds("offline-banner"))
        val card = requireNotNull(bounds("crash-report-prompt"))
        assertTrue(card.top >= banner.bottom, "the card at $card starts below the banner at $banner")
        outage(false)
        assertEquals(alone, bounds("crash-report-prompt"), "the card returns to its place")
    }
}
