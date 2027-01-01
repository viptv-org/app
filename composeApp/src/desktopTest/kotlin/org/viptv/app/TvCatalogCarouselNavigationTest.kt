package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvNavigation
import org.viptv.app.components.TvTabFocus
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.features.browse.CatalogCarouselSlideMillis
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.home.CardActions
import org.viptv.app.features.home.LocalCardActions
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(180)
class TvCatalogCarouselNavigationTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val surface = Surfaces.tv

    private fun card(kind: String, index: Int) = Card(
        MediaIdentity("$kind-$index", kind, emptyList()),
        provider_id = "addon:1",
        title = "Title $index",
        badges = emptyList(),
    )

    private val movies = List(28) { card("movie", it) }
    private val series = List(28) { card("series", it) }
    private val genre = QueryControl(
        "genre", "Genre", ControlKind.SINGLECHOICE, false,
        listOf(Choice("drama", "Drama"), Choice("comedy", "Comedy")),
    )
    private fun controlsFor(type: String) = DiscoveryControls(
        "stremio", listOf(type), emptyList(),
        catalogs = listOf(DiscoveryCatalog("top", "Popular", type, "c1", controls = listOf(genre), connection_name = "Cinemeta")),
        discovery = FeatureAvailability("Available"),
        search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"),
        calendar = FeatureAvailability("Unsupported"),
    )

    private inner class Harness(
        val screen: Screen,
        val played: MutableList<String> = mutableListOf(),
        content: @Composable () -> Unit,
    ) : AutoCloseable {
        private var focusManager: FocusManager? = null
        private var timeNanos = 0L
        private val tabs = TvTabFocus {}.also { it.chose(screen) }
        private val actions = CardActions(
            play = { played += it.title },
            toggleSave = {},
            isSaved = { false },
        )
        private val scene = surface.scene(deterministicImages) {
            surface.Themed {
                focusManager = LocalFocusManager.current
                CompositionLocalProvider(LocalTvTabFocus provides tabs, LocalCardActions provides actions) {
                    Column(Modifier.fillMaxSize().background(Palette.background)) {
                        TvNavigation(screen, null) {}
                        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                    }
                }
            }
        }

        init { frames(40) }

        fun frames(count: Int = 12) = repeat(count) {
            timeNanos += FRAME_NANOS
            scene.renderSettlingFrame(timeNanos, it, count)
        }

        fun millisUntil(text: String): Long {
            val started = timeNanos
            scene.renderUntil(timeout = 60.seconds, what = text, from = started / FRAME_NANOS + 1) { timeNanos += FRAME_NANOS; texts().any { text in it } }
            return (timeNanos - started) / 1_000_000L
        }

        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode): String = (
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            ).joinToString(" ")

        fun texts(): List<String> = nodes().map(::text)

        fun focusedText(): String = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.let { node -> flatten(node).joinToString(" ") { text(it) }.trim() }.orEmpty()

        fun press(key: Key, frames: Int = 12) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            frames(frames)
            val direction = when (key) {
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                else -> null
            }
            if (!consumed && direction != null) {
                focusManager!!.moveFocus(direction)
                frames(frames)
            }
        }

        override fun close() = scene.close()
    }

    @Test fun moviesHeroTakesOneDownToGridAndClampsHorizontalToActions() {
        Harness(Screen.Movies) {
            TvBrowseScreen(movies, false, {}, controls = controlsFor("movie"), query = BrowseQuery("movie", "top", "c1"), screen = Screen.Movies)
        }.use { tv ->
            // Nav -> Down -> Filter bar -> Down -> Hero Play button (never backdrop or UP NEXT)
            tv.press(Key.DirectionDown)
            val filterText = tv.focusedText()
            assertFalse("Play" in filterText, "First Down from nav should focus filters, got '$filterText'")
            tv.press(Key.DirectionDown)
            assertEquals("Play", tv.focusedText(), "Down from filters should land directly on hero Play")

            // Left on Play clamps on Play (never cycles slides or leaves hero)
            tv.press(Key.DirectionLeft)
            assertEquals("Play", tv.focusedText(), "Left on Play must stay clamped on Play")

            // ONE single Down from Play must jump straight to the cards grid (Title 0), NEVER right to My List
            tv.press(Key.DirectionDown)
            assertTrue(tv.focusedText().startsWith("Title 0"), "ONE Down from Play must focus Title 0, got '${tv.focusedText()}'")

            // ONE Up from top row of grid returns to Play
            tv.press(Key.DirectionUp)
            assertEquals("Play", tv.focusedText(), "Up from Title 0 must return to hero Play")

            // Right traverses Play -> My List -> Details, clamping at Details
            tv.press(Key.DirectionRight)
            assertTrue("My List" in tv.focusedText(), "Right from Play should focus My List, got '${tv.focusedText()}'")
            tv.press(Key.DirectionDown)
            assertTrue(tv.focusedText().startsWith("Title 0"), "ONE Down from My List must focus Title 0, got '${tv.focusedText()}'")

            tv.press(Key.DirectionUp)
            tv.press(Key.DirectionRight)
            tv.press(Key.DirectionRight)
            assertTrue("Details" in tv.focusedText(), "Right from My List should focus Details, got '${tv.focusedText()}'")
            tv.press(Key.DirectionRight)
            assertTrue("Details" in tv.focusedText(), "Right on Details must clamp on Details, got '${tv.focusedText()}'")

            // ONE Down from Details goes straight to grid
            tv.press(Key.DirectionDown)
            assertTrue(tv.focusedText().startsWith("Title 0"), "ONE Down from Details must focus Title 0, got '${tv.focusedText()}'")

            // ONE Up from My List goes straight to filters (never sideways to Play)
            tv.press(Key.DirectionUp)
            tv.press(Key.DirectionRight)
            tv.press(Key.DirectionUp)
            assertFalse("Play" in tv.focusedText() || "My List" in tv.focusedText(),
                "ONE Up from My List must reach filters above, got '${tv.focusedText()}'")
        }
    }

    @Test fun seriesHeroLineupIsNonNavigableAndRotatesStrictlyOnTimer() {
        Harness(Screen.Series) {
            TvBrowseScreen(series, false, {}, controls = controlsFor("series"), query = BrowseQuery("series", "top", "c1"), screen = Screen.Series)
        }.use { tv ->
            tv.press(Key.DirectionDown) // filters
            tv.press(Key.DirectionDown) // hero Play
            assertEquals("Play", tv.focusedText(), "Entering Series hero must land on Play")

            // Counter starts at 01 / 05 (capped to 5 featured cards)
            assertTrue(tv.texts().any { "01 / 05" in it }, "Series lineup counter should start at 01 / 05")

            // Right -> My List -> Details -> Right clamps at Details (NEVER enters right-side lineup list)
            tv.press(Key.DirectionRight)
            assertTrue("My List" in tv.focusedText(), "Expected My List, got '${tv.focusedText()}'")
            tv.press(Key.DirectionRight)
            assertTrue("Details" in tv.focusedText(), "Expected Details, got '${tv.focusedText()}'")
            tv.press(Key.DirectionRight)
            assertTrue("Details" in tv.focusedText(), "Right on Details must never focus right-side lineup, got '${tv.focusedText()}'")

            // ONE Down from Details goes straight to Title 0
            tv.press(Key.DirectionDown)
            assertTrue(tv.focusedText().startsWith("Title 0"), "ONE Down from Series hero must focus Title 0, got '${tv.focusedText()}'")

            // Up back to Play -> verify ONE Down from Play goes straight to Title 0
            tv.press(Key.DirectionUp)
            assertEquals("Play", tv.focusedText())
            tv.press(Key.DirectionDown)
            assertTrue(tv.focusedText().startsWith("Title 0"), "ONE Down from Series Play must focus Title 0, got '${tv.focusedText()}'")

            // Return to Play and verify timer advances featured slide automatically while keeping focus on Play
            tv.press(Key.DirectionUp)
            assertEquals("Play", tv.focusedText())
            assertTrue(tv.texts().any { "01 / 05" in it }, "D-pad moves must not have changed lineup index")
            tv.millisUntil("02 / 05")
            val stayed = tv.millisUntil("03 / 05")
            assertTrue(stayed >= CatalogCarouselSlideMillis - 2 * FRAME.inWholeMilliseconds, "A slide stayed for $stayed ms")
            assertEquals("Play", tv.focusedText(), "Timer slide advance must keep focus on Play")
        }
    }

    @Test fun libraryHeroTakesOneDownToGridAndClampsToActions() {
        Harness(Screen.Library) {
            TvLibraryScreen(movies, true, {}, {})
        }.use { tv ->
            // Nav -> Down -> Segmented control -> Down -> Library filters -> Down -> Hero Play
            tv.press(Key.DirectionDown)
            tv.press(Key.DirectionDown)
            tv.press(Key.DirectionDown)
            assertEquals("Play", tv.focusedText(), "Entering Library hero must land on Play, got '${tv.focusedText()}'")

            // ONE Down from Play goes straight to Title 0
            tv.press(Key.DirectionDown)
            assertTrue(tv.focusedText().startsWith("Title 0"), "ONE Down from Library Play must focus Title 0, got '${tv.focusedText()}'")

            // Up returns to Play; Right -> My List -> Details -> clamps on Details
            tv.press(Key.DirectionUp)
            assertEquals("Play", tv.focusedText())
            tv.press(Key.DirectionRight)
            assertTrue("My List" in tv.focusedText(), "Expected My List, got '${tv.focusedText()}'")
            tv.press(Key.DirectionRight)
            assertTrue("Details" in tv.focusedText(), "Expected Details, got '${tv.focusedText()}'")
            tv.press(Key.DirectionRight)
            assertTrue("Details" in tv.focusedText(), "Right on Details must clamp on Details, got '${tv.focusedText()}'")
        }
    }
}
