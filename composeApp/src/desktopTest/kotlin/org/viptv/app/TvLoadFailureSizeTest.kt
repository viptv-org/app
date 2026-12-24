@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarScreen
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.features.entry.TvProfiles
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.features.settings.TvPreferencesFailure
import org.viptv.app.features.sources.SourceOpenFailureCard
import org.viptv.app.features.sources.TvSourcesScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity

/**
 * A TV page draws everything in proportion to its width. The same picture laid out at 960 and at 1920 dp wide
 * therefore has the same text sizes in pixels, and a piece that ignores the TV scale changes size between the two.
 */
@TestTimeout(300)
class TvLoadFailureSizeTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Failure(val name: String, val shows: String, val content: @Composable () -> Unit)

    private val movie = Card(identity = MediaIdentity("harbour-lights", "movie", emptyList()), provider_id = "preview",
        title = "Harbour Lights", description = "A lighthouse keeper keeps a coastal town on time.", badges = emptyList())
    private val episode = movie.copy(identity = MediaIdentity("harbour-lights-1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        title = "First Light")

    private val failures = listOf(
        Failure("title, episodes", MESSAGE) {
            TvDetailsScreen(DetailSnapshot(movie, episodes = emptyList()), false, MESSAGE, {}, retry = {})
        },
        Failure("title, whole page", MESSAGE) { TvDetailsScreen(null, false, MESSAGE, {}, retry = {}, back = {}) },
        Failure("title, more episodes", MESSAGE) {
            TvDetailsScreen(DetailSnapshot(movie, episodes = listOf(episode)), false, null, {}, pageError = MESSAGE, retryPage = {})
        },
        Failure("title, add-on", "Harbour Add-on didn’t respond") {
            TvDetailsScreen(DetailSnapshot(movie, episodes = emptyList()), false, null, {}, failures = listOf(ADDON))
        },
        Failure("calendar", MESSAGE) { TvCalendarScreen(emptyList(), emptyList(), {}, {}, busy = false, error = MESSAGE, retry = {}) },
        Failure("calendar, reload", MESSAGE) {
            TvCalendarScreen(emptyList(), listOf(CalendarEntry("1", "", "20:00", movie)), {}, {}, busy = false, error = MESSAGE, retry = {})
        },
        Failure("history", MESSAGE) { TvHistoryScreen(emptyList(), false, MESSAGE, open = {}, clear = {}, back = {}, retry = {}) },
        Failure("My List", MESSAGE) { TvLibraryScreen(emptyList(), true, {}, {}, busy = false, error = MESSAGE, retry = {}) },
        Failure("Home", MESSAGE) { TvHomeScreen(null, {}, {}, {}, {}, null, busy = false, error = MESSAGE) },
        Failure("browse", MESSAGE) { TvBrowseScreen(emptyList(), false, {}, error = MESSAGE, retry = {}) },
        Failure("browse, reload and more", MESSAGE) {
            TvBrowseScreen(listOf(movie), false, {}, error = MESSAGE, retry = {}, pageError = MESSAGE, more = {}, failures = listOf(ADDON))
        },
        Failure("search", MESSAGE) { TvSearchScreen("harbour", emptyList(), emptyList(), false, MESSAGE, {}, {}, {}, retry = {}) },
        Failure("search, one add-on", "This search provider could not respond. Try again.") {
            TvSearchScreen("harbour", listOf(movie), emptyList(), false, null, {}, {}, {}, retry = {}, searchRows = listOf(
                SearchResultRow("1:movie:one", "Harbour titles", "preview", 1, cards = listOf(movie)),
                SearchResultRow("2:movie:two", "Harbour catalog", "preview", 2, state = "Failed", error_code = "search_failed")))
        },
        Failure("sources", MESSAGE) { TvSourcesScreen(movie, emptyList(), false, MESSAGE, {}, {}, retry = {}) },
        Failure("source open", MESSAGE) { Scaled { SourceOpenFailureCard(MESSAGE, {}, television = true, scale = it) } },
        Failure("settings", MESSAGE) { Scaled { TvPreferencesFailure("Playback", MESSAGE, false, it, FocusRequester(), FocusRequester(), {}) } },
        Failure("profiles", MESSAGE) { TvProfiles(emptyList(), false, MESSAGE, false, false, {}, {}, {}, {}, {}) },
    )

    @Composable
    private fun Scaled(content: @Composable (Float) -> Unit) = BoxWithConstraints { content(maxWidth / 1920.dp) }

    @Test fun everyTvLoadFailureKeepsItsTextInProportionToThePage() = runBlocking {
        val problems = mutableListOf<String>()
        for (failure in failures) {
            val narrow = sizes(Surfaces.tv, failure)
            val wide = sizes(WIDE, failure)
            if (narrow.keys != wide.keys) problems += "${failure.name}: draws ${narrow.keys} at 960 dp and ${wide.keys} at 1920 dp"
            for ((text, size) in narrow) {
                val other = wide[text] ?: continue
                if (abs(size - other) > .5f) problems += "${failure.name}: '$text' is $size px at 960 dp and $other px at 1920 dp"
                if (size < SMALLEST_TV_TEXT - .01f) problems += "${failure.name}: '$text' is $size px, below $SMALLEST_TV_TEXT"
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private suspend fun sizes(surface: TestSurface, failure: Failure): Map<String, Float> {
        val scene = surface.scene(deterministicImages) { surface.Themed { failure.content() } }
        return try {
            val frame = scene.awaitRender(what = "'${failure.shows}' on ${failure.name}, ${surface.name}") { failure.shows in textSizes(scene) }
            scene.capture("VIPTV_TV_FAILURE_CAPTURE_DIR", surface, failure.name.replace(Regex("[^A-Za-z]+"), "-"), frame * FRAME_NANOS)
            textSizes(scene)
        } finally { scene.close() }
    }

    private fun textSizes(scene: ImageComposeScene): Map<String, Float> = scene.semanticsOwners
        .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        .mapNotNull { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            val input = results.singleOrNull()?.layoutInput ?: return@mapNotNull null
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }
            text?.let { it to with(input.density) { input.style.fontSize.toPx() } }
        }.toMap()

    private companion object {
        const val MESSAGE = "The provider couldn’t load this."
        const val SMALLEST_TV_TEXT = 18f
        val WIDE = TestSurface("tv-1920", 1920, 1080, 1f, FormFactor.Television)
        val ADDON = AddonFailure(1, "Harbour Add-on", "timeout")
    }
}
