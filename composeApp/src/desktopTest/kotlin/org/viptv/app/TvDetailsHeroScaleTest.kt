@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.details.TV_DETAIL_BACKDROP_TAG
import org.viptv.app.features.details.TV_DETAIL_EPISODES_TAG
import org.viptv.app.features.details.TV_DETAIL_HERO_ACTIONS_TAG
import org.viptv.app.features.details.TV_DETAIL_HERO_TAG
import org.viptv.app.features.details.TV_DETAIL_RECOMMENDATIONS_TAG
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.features.settings.TvDisplayPreferences
import org.viptv.app.features.settings.tvTextScale
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewTvDetails
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.DetailSnapshot

@TestTimeout(600)
@RunWith(CaseRunner::class)
class TvDetailsHeroScaleTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val scales = listOf("Default", "Large", "Larger").map { tvTextScale(TvDisplayPreferences(textSize = it)) }
    private val surfaces = scales.map { TestSurface("tv-$it", 960, 540, 2f, FormFactor.Television, tvTextScale = it) }
    private val longTitle = "The Remarkably Long Night of the Very Last Train Out of Town"
    private var focusManager: FocusManager? = null

    private data class Fixture(val name: String, val detail: DetailSnapshot, val extras: TvDetailExtras)

    private fun series(title: String, logo: String?) =
        PreviewTvDetails.series.copy(item = PreviewTvDetails.series.item.copy(title = title, logo = logo))

    private fun movie(title: String, logo: String?) =
        PreviewTvDetails.movie.copy(item = PreviewTvDetails.movie.item.copy(title = title, logo = logo))

    private fun extras(resume: Boolean) = if (resume)
        TvDetailExtras(PreviewTvDetails.episodes[1], "Resume S1 E2", "38m left", PreviewTvDetails.recommendations)
    else TvDetailExtras(recommendations = PreviewTvDetails.recommendations)

    private val fixtures = listOf(
        Fixture("logo-one-resume", series("The End of Oak Street", PreviewTvDetails.series.item.logo), extras(true)),
        Fixture("logo-one-plain", series("The End of Oak Street", PreviewTvDetails.series.item.logo), extras(false)),
        Fixture("logo-two-resume", series(longTitle, PreviewTvDetails.series.item.logo), extras(true)),
        Fixture("logo-two-plain", series(longTitle, PreviewTvDetails.series.item.logo), extras(false)),
        Fixture("no-logo-one-resume", series("The End of Oak Street", null), extras(true)),
        Fixture("no-logo-two-plain", series(longTitle, null), extras(false)),
        Fixture("movie-logo-two-resume", movie(longTitle, PreviewTvDetails.series.item.logo), extras(true)),
        Fixture("movie-no-logo-one-plain", movie("The End of Oak Street", null), extras(false)),
    )

    @Composable
    private fun Page(detail: DetailSnapshot?, extras: TvDetailExtras, busy: Boolean = false, requestInitialFocus: Boolean = true) =
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            focusManager = LocalFocusManager.current
            TvDetailsScreen(detail, busy = busy, error = null, sources = {}, extras = extras, requestInitialFocus = requestInitialFocus)
        }

    private fun nodes(scene: ImageComposeScene, merged: Boolean = false): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(merged) }

    private fun tagged(scene: ImageComposeScene, tag: String): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun label(node: SemanticsNode): String =
        listOfNotNull(node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).joinToString(" ")

    private fun focusedNode(scene: ImageComposeScene): SemanticsNode? =
        nodes(scene, merged = true).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun focusedLabel(scene: ImageComposeScene): String = focusedNode(scene)?.let(::label).orEmpty()

    private class Measured(var heroHeight: Float = 0f, var episodesHeight: Float = 0f)

    private fun scrollPosition(scene: ImageComposeScene, measured: Measured): Float {
        val hero = tagged(scene, TV_DETAIL_HERO_TAG)
        val episodes = tagged(scene, TV_DETAIL_EPISODES_TAG)
        val recommendations = tagged(scene, TV_DETAIL_RECOMMENDATIONS_TAG)
        hero?.let { measured.heroHeight = it.size.height.toFloat() }
        episodes?.let { measured.episodesHeight = it.size.height.toFloat() }
        return when {
            hero != null -> -hero.positionInRoot.y
            episodes != null -> measured.heroHeight - episodes.positionInRoot.y
            recommendations != null -> measured.heroHeight + measured.episodesHeight - recommendations.positionInRoot.y
            else -> 0f
        }
    }

    private fun checkBackdrop(scene: ImageComposeScene, measured: Measured, where: String, failures: MutableList<String>, frame: Int) {
        val backdrop = tagged(scene, TV_DETAIL_BACKDROP_TAG) ?: return
        val scroll = scrollPosition(scene, measured)
        val drift = abs(backdrop.positionInRoot.y + scroll)
        if (drift > 1f) failures += "$where frame $frame: backdrop is at ${backdrop.positionInRoot.y}, scroll is $scroll"
    }

    private fun assertFocusedVisible(scene: ImageComposeScene, surface: TestSurface, what: String, failures: MutableList<String>) {
        val node = focusedNode(scene) ?: run { failures += "$what: nothing is focused"; return }
        val b = node.boundsInRoot
        if (b.width <= 0f || b.height <= 0f || b.top < -0.5f || b.bottom > surface.height + 0.5f ||
            b.left < -0.5f || b.right > surface.width + 0.5f)
            failures += "$what: the focused ${label(node)} is not fully visible ($b on ${surface.width}x${surface.height})"
    }

    private fun press(scene: ImageComposeScene, key: Key, focusManager: FocusManager) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) when (key) {
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            else -> Unit
        }
    }

    @Test fun theHeroKeepsItsGapAndStaysInsideItsSlotAtScaleOne() = runBlocking {
        val failures = mutableListOf<String>()
        for (surface in surfaces) for (fixture in fixtures) {
            val scene = surface.scene(deterministicImages) {
                surface.Themed { Page(fixture.detail, fixture.extras, requestInitialFocus = false) }
            }
            try {
                val measured = Measured()
                scene.awaitRender(what = "${fixture.name} @${surface.tvTextScale}") {
                    tagged(scene, TV_DETAIL_HERO_TAG) != null && tagged(scene, TV_DETAIL_HERO_ACTIONS_TAG) != null &&
                        (tagged(scene, TV_DETAIL_EPISODES_TAG) != null || tagged(scene, TV_DETAIL_RECOMMENDATIONS_TAG) != null)
                }
                val hero = tagged(scene, TV_DETAIL_HERO_TAG)!!
                val actions = tagged(scene, TV_DETAIL_HERO_ACTIONS_TAG)!!
                val next = tagged(scene, TV_DETAIL_EPISODES_TAG) ?: tagged(scene, TV_DETAIL_RECOMMENDATIONS_TAG)!!
                val scale = surface.widthDp / 1920f
                val minGap = 32f * scale * surface.density
                val gap = next.positionInRoot.y - (actions.positionInRoot.y + actions.size.height)
                if (gap < minGap - 0.5f)
                    failures += "${fixture.name} @${surface.tvTextScale}: hero gap is $gap, expected at least $minGap"
                if (abs(scrollPosition(scene, measured)) > 0.5f)
                    failures += "${fixture.name} @${surface.tvTextScale}: the page opened scrolled to ${scrollPosition(scene, measured)}"
                checkBackdrop(scene, measured, "${fixture.name} @${surface.tvTextScale}", failures, 0)
                if (surface.tvTextScale == 1f) {
                    val expected = 816f * scale * surface.density
                    if (abs(hero.size.height - expected) > 0.5f)
                        failures += "${fixture.name} @1.0: hero height ${hero.size.height} moved from $expected"
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    data class Walk(val fixture: String, val textScale: Float) {
        override fun toString() = "$fixture @$textScale"
    }

    private val walks = listOf("logo-one-plain", "logo-two-resume").flatMap { fixture -> scales.map { Walk(fixture, it) } }

    @Test @Each("walks") fun focusMovesKeepTheBackdropOnTheRealScrollPosition(walk: Walk) = runBlocking {
        val failures = mutableListOf<String>()
        val surface = surfaces.single { it.tvTextScale == walk.textScale }
        val fixture = fixtures.single { it.name == walk.fixture }
        val where = "$walk"
        val scene = surface.scene(deterministicImages) { surface.Themed { Page(fixture.detail, fixture.extras) } }
        try {
            val fm = requireNotNull(focusManager)
            val measured = Measured()
            var frames = 0
            var frame = scene.awaitRender(what = "$where hero focused") {
                frames++
                checkBackdrop(scene, measured, "$where load", failures, frames)
                tagged(scene, TV_DETAIL_HERO_TAG) != null && focusedLabel(scene).let {
                    it.contains("Play") || it.contains("Resume S1 E2")
                }
            }
            assertFocusedVisible(scene, surface, "$where hero", failures)

            suspend fun settle(what: String, done: (Int) -> Boolean): Long {
                var stable = 0
                var lastScroll = Float.NaN
                var lastFocus = ""
                return scene.awaitRender(from = frame, what = "$where $what") {
                    frames++
                    checkBackdrop(scene, measured, "$where $what", failures, frames)
                    val scroll = scrollPosition(scene, measured)
                    val focus = focusedLabel(scene)
                    val ready = done(frames) && abs(scroll - lastScroll) < 0.5f && focus == lastFocus
                    if (ready) stable++ else { stable = 0; lastScroll = scroll; lastFocus = focus }
                    stable >= 12
                }
            }

            val heroLabel = focusedLabel(scene)
            press(scene, Key.DirectionDown, fm)
            frame = settle("episodes focused") { focusedLabel(scene) != heroLabel && abs(scrollPosition(scene, measured) - measured.heroHeight) < 0.5f }
            assertFocusedVisible(scene, surface, "$where episodes", failures)
            if (abs((tagged(scene, TV_DETAIL_EPISODES_TAG)?.positionInRoot?.y ?: 999f)) > 0.5f)
                failures += "$where episodes: the shelf did not land at the viewport top (${tagged(scene, TV_DETAIL_EPISODES_TAG)?.positionInRoot?.y})"

            val episodeLabel = focusedLabel(scene)
            press(scene, Key.DirectionUp, fm)
            frame = settle("season selector focused") { focusedLabel(scene) != episodeLabel && focusedLabel(scene).isNotEmpty() }
            press(scene, Key.DirectionUp, fm)
            frame = settle("hero again") { focusedLabel(scene) == heroLabel && abs(scrollPosition(scene, measured)) < 0.5f }
            assertFocusedVisible(scene, surface, "$where hero again", failures)

            press(scene, Key.DirectionDown, fm)
            frame = settle("episodes focused again") { focusedLabel(scene) != heroLabel && abs(scrollPosition(scene, measured) - measured.heroHeight) < 0.5f }
            assertFocusedVisible(scene, surface, "$where episodes again", failures)
            val episodeAgain = focusedLabel(scene)
            press(scene, Key.DirectionDown, fm)
            frame = settle("recommendations focused") {
                focusedLabel(scene) != episodeAgain && PreviewTvDetails.recommendations.any { focusedLabel(scene).contains(it.title) }
            }
            assertFocusedVisible(scene, surface, "$where recommendations", failures)
            if (abs(tagged(scene, TV_DETAIL_RECOMMENDATIONS_TAG)?.positionInRoot?.y ?: 999f) > 0.5f)
                failures += "$where recommendations: the shelf did not land at the viewport top (${tagged(scene, TV_DETAIL_RECOMMENDATIONS_TAG)?.positionInRoot?.y})"
        } finally { scene.close() }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun theBackdropFollowsScrollWhileThePageLoads() = runBlocking {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val fixture = fixtures.first { it.name == "logo-two-resume" }
            val where = "load @${surface.tvTextScale}"
            val detail: MutableState<DetailSnapshot?> = mutableStateOf(null)
            val busy: MutableState<Boolean> = mutableStateOf(true)
            val scene = surface.scene(deterministicImages) {
                surface.Themed { Page(detail.value, fixture.extras, busy = busy.value) }
            }
            try {
                val measured = Measured()
                var frames = 0
                var frame = scene.awaitRender(what = "$where first paint") {
                    frames++
                    checkBackdrop(scene, measured, "$where loading", failures, frames)
                    nodes(scene).any { node -> label(node).contains("Loading title details") }
                }
                detail.value = fixture.detail
                frame = scene.awaitRender(from = frame, what = "$where hero") {
                    frames++
                    checkBackdrop(scene, measured, "$where hero", failures, frames)
                    tagged(scene, TV_DETAIL_HERO_TAG) != null && focusedLabel(scene).let {
                        it.contains("Play") || it.contains("Resume S1 E2")
                    }
                }
                busy.value = false
                var stable = 0
                var lastScroll = Float.NaN
                frame = scene.awaitRender(from = frame, what = "$where episodes") {
                    frames++
                    checkBackdrop(scene, measured, "$where episodes", failures, frames)
                    val scroll = scrollPosition(scene, measured)
                    val ready = tagged(scene, TV_DETAIL_EPISODES_TAG) != null && abs(scroll - lastScroll) < 0.5f
                    if (ready) stable++ else { stable = 0; lastScroll = scroll }
                    stable >= 12
                }
                if (abs(scrollPosition(scene, measured)) > 0.5f)
                    failures += "$where: the page moved to ${scrollPosition(scene, measured)} while loading"
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
