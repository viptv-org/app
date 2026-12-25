@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsNode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.isText
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.components.LocalPendingAction
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarPreview
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailHero
import org.viptv.app.features.home.TvHero
import org.viptv.app.guardrails.TestTimeout
import org.viptv.engine.wire.Card

@TestTimeout(180)
class TvButtonContentCentredTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aButtonWiderThanItsContentHasTheSameRoomOnBothSides() {
        val problems = everyButton { button, surface ->
            val (left, right) = open(button, surface).use { it.room(button.label) }
            if (abs(left - right) <= ICON_ROOM) null else "$left px free on the left, $right px on the right"
        }
        assertEquals(emptyList(), problems)
    }

    @Test fun aButtonKeepsItsSizeAndItsLabelInPlaceWhileThePlayIsPending() {
        val problems = everyButton { button, surface ->
            val target = button.plays ?: return@everyButton null
            val (idle, pending) = listOf(null, cardLookupKey(target)).map { key -> open(button, surface, key).use { it.places(button.label) } }
            if (idle == pending) null else "moves from $idle to $pending"
        }
        assertEquals(emptyList(), problems)
    }

    private fun everyButton(find: (TvWideButton, TestSurface) -> String?) = TvWideButtons.all.flatMap { button ->
        TvTextAndRingRoomTest.TEXT_SIZES.mapNotNull { surface -> find(button, surface)?.let { "${button.name} at text size ${surface.tvTextScale}: $it" } }
    }

    private fun open(button: TvWideButton, surface: TestSurface, pending: String? = null) =
        TvPageScene(deterministicImages, surface, button.page(pending))

    private fun TvPageScene.places(label: String) = button(label).let { listOf(it.box(), it.text(label)!!.box()) }

    private fun TvPageScene.room(label: String): Pair<Int, Int> {
        assertTrue(focus(button(label)), "'$label' takes the focus")
        val box = button(label).box()
        val pixels = pixels()
        val rows = box.top.roundToInt() + CORNER until box.bottom.roundToInt() - CORNER
        val columns = box.left.roundToInt() + 2 until box.right.roundToInt() - 2
        val inked = columns.filter { x -> rows.any { y -> pixels.getColor(x, y).let { maxOf(it shr 16 and 255, it shr 8 and 255, it and 255) } < DARK } }
        return inked.first() - columns.first to columns.last - inked.last()
    }

    private companion object {
        const val ICON_ROOM = 10
        const val CORNER = 16
        const val DARK = 128
    }
}

internal class TvWideButton(val name: String, val label: String, val plays: Card?, private val content: @Composable (scale: Float) -> Unit) {
    fun page(pending: String? = null) = TvPages.state(TvStatePage(name) { scale ->
        CompositionLocalProvider(LocalPendingAction provides pending) { content(scale) }
    })
}

// Not by its name: that starts with the spinner's while the play is pending.
internal fun TvPageScene.button(label: String): SemanticsNode = controls().single { it.text(label) != null }

private fun SemanticsNode.text(label: String): SemanticsNode? = TvPageScene.flatten(this).firstOrNull { it.isText() && it.label() == label }

internal object TvWideButtons {
    private val movie = FakeDownloads.movie(title = "The Glass Harbour").copy(description = "A lighthouse keeper finds a ship that left port a century ago.")
    private val series = Card(FakeDownloads.episode(1, 2).parent_identity!!, provider_id = "addon:cinemeta", title = "The Glass Harbour", badges = emptyList())
    private val episode = FakeDownloads.episode(1, 2, progress = 0.4)
    private val release = CalendarEntry("release", "2026-12-24", "20:00", movie, description = movie.description)

    val all = listOf(
        TvWideButton("home-hero", "Play", movie) { TvHero(movie, {}, {}) },
        details("details-movie", "Play", movie, TvDetailExtras(), movie),
        details("details-first-episode", "Play S1 E1", series, TvDetailExtras(resumeLabel = "Play S1 E1"), series),
        details("details-next-episode", "Play S1 E2", series,
            TvDetailExtras(resume = FakeDownloads.episode(1, 2), resumeLabel = "Play S1 E2"), FakeDownloads.episode(1, 2)),
        details("details-resume", "Resume S1 E2", series,
            TvDetailExtras(resume = episode, resumeLabel = "Resume S1 E2", remaining = "32 min left"), episode),
        TvWideButton("calendar-preview", "View details", null) { scale ->
            TvCalendarPreview(release, null, scale, remember { FocusRequester() }, null, remember { FocusRequester() }, {}, {})
        },
    )

    private fun details(name: String, label: String, card: Card, extras: TvDetailExtras, plays: Card) = TvWideButton(name, label, plays) { scale ->
        TvDetailHero(card, extras, scale, play = {}, save = {}, trailer = {}, restart = null, first = remember { FocusRequester() },
            down = null, requestInitialFocus = false)
    }
}
