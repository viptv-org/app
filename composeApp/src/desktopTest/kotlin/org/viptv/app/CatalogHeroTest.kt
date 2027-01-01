package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.navigate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(180)
@RunWith(CaseRunner::class)
internal class CatalogHeroTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val screens = listOf(Screen.Movies, Screen.Series, Screen.Library)
    private val pointerLayouts = listOf(Surfaces.desktop1280, Surfaces.web)
    private val Screen.type get() = if (this == Screen.Series) "series" else "movie"

    private fun on(surface: TestSurface, screen: Screen, check: RetryApp.() -> Unit) = RetryApp(surface, images, density = 1f).use { app ->
        app.frames(10)
        app.controller.navigate(screen)
        app.until("the hero") { !app.state.busy && app.heroes().isNotEmpty() }
        app.frames(20)
        app.check()
    }

    private fun RetryApp.heroes() = nodes().filter { it.config.getOrNull(SemanticsProperties.StateDescription)?.matches(Regex("\\d+ of \\d+")) == true }
    private fun RetryApp.slide() = heroes().single().config[SemanticsProperties.StateDescription]
    private fun RetryApp.title(screen: Screen, slide: Int) = server.card(screen.type, slide - 1).title
    private fun RetryApp.previews() = nodes().filter { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label?.let { it.startsWith("Harbor Lights") || it.startsWith("Quiet Orbit") } == true
    }

    private fun RetryApp.tap(at: Offset) {
        for (event in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) { scene.sendPointerEvent(event, at); frames(2) }
        clock.settle()
        frames(10)
    }

    private fun RetryApp.tap(node: SemanticsNode) = tap(node.boundsInRoot.center)

    private fun RetryApp.untilSlide(slide: Int) {
        val deadline = TimeSource.Monotonic.markNow() + 60.seconds
        while (!slide().startsWith("$slide of")) {
            check(!deadline.hasPassedNow()) { "timed out on slide ${slide()} waiting for $slide" }
            frames(2)
        }
    }

    @Test @Each("screens") fun aClickOnAPreviewShowsItAndAClickOnTheHeroOpensIt(screen: Screen) {
        for (surface in pointerLayouts) on(surface, screen) {
            val second = title(screen, 2)
            tap(previews().first { it.config[SemanticsActions.OnClick].label == second })
            assertEquals("2 of 5", slide(), "$surface")
            assertEquals(screen, state.screen, "$surface")
            val hero = heroes().single().boundsInRoot
            tap(if (screen == Screen.Series) Offset(hero.center.x, hero.top + 8f) else hero.center)
            assertEquals(Screen.Details, state.screen, "$surface")
            assertEquals(second, state.detail?.item?.title, "$surface")
        }
    }

    @Test @Each("screens") fun onlyTheButtonsTakeTheFocus(screen: Screen) {
        for (surface in pointerLayouts + Surfaces.tv) on(surface, screen) {
            focus(nodes().first { label(it) == "Play" })
            val clickable = heroes() + previews()
            assertTrue(clickable.size >= 2, "$surface: ${clickable.map(::label)}")
            for (node in clickable) {
                focus(node)
                assertEquals(listOf("Play"), focused(), "$surface: ${label(node)} took the focus")
            }
        }
    }

    @Test @Each("screens") fun theButtonsActOnTheSlideThatIsShown(screen: Screen) = on(Surfaces.tv, screen) {
        untilSlide(2)
        assertEquals(listOf("Play"), focused())
        key(Key.DirectionRight); key(Key.DirectionRight); frames(4)
        assertEquals(listOf("Details"), focused())
        untilSlide(3)
        assertEquals(listOf("Details"), focused())
        key(Key.Enter)
        clock.settle(); frames(20)
        assertEquals(title(screen, 3), state.detail?.item?.title)
        back()
        until("the page") { state.screen == screen && heroes().isNotEmpty() && focused().isNotEmpty() }
        frames(20)
        assertEquals("3 of 5", slide())
        assertEquals(listOf("Play"), focused())
        controller.mutable.value = state.copy(detail = null)
        key(Key.Enter)
        until("the title to play") { state.sourceTitle != null }
        assertEquals(title(screen, 3), (state.detail?.item ?: state.sourceTitle)?.title)
    }

    @Test fun aSaveStaysWithItsTitleWhenTheSlideChanges() = on(Surfaces.tv, Screen.Movies) {
        key(Key.DirectionRight); frames(4)
        assertEquals(listOf("Add to My List"), focused())
        held {
            key(Key.Enter); frames(4)
            val saving = state.mutations.entries.keys
            assertEquals(1, saving.size)
            untilSlide(2)
            assertEquals(listOf("Add to My List"), focused(), "the next title is not the one being saved")
            assertEquals(saving, state.mutations.entries.keys)
        }
    }

    @Test @Each("screens") fun aHeroAtRestDoesNotKeepTheWindowDrawing(screen: Screen) {
        for (surface in pointerLayouts + Surfaces.tv) on(surface, screen) {
            frames(150)
            val drawing = (1..120).count { frames(); scene.hasInvalidations() }
            assertTrue(drawing < 60, "$surface: $drawing of 120 frames asked for another")
        }
    }
}
