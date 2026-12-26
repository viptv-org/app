package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(180)
class PlayerFailureClosesPanelsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Layout(val label: String, val width: Int, val height: Int, val phone: Boolean, val television: Boolean) {
        Tv("tv", 1920, 1080, phone = false, television = true),
        Phone("phone", 844, 390, phone = true, television = false),
        Tablet("tablet", 1280, 800, phone = true, television = false),
        Desktop("desktop", 1440, 900, phone = false, television = false),
    }

    private enum class Panel { Tracks, Episodes, Sync, UpNext }

    private val show = Card(MediaIdentity("fixture-show", "series", emptyList()), provider_id = "addon:7", title = "Fixture Show", badges = emptyList())
    private fun episode(number: Long) = Card(
        MediaIdentity("fixture-show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:7", title = "Episode $number", badges = emptyList(), parent_identity = show.identity)
    private val current = episode(90)
    private val next = episode(91)
    private val headline = "This download stopped working"

    @Test fun theFailurePageClosesAnOpenPanelSoOneBackLeavesThePlayer() {
        for (layout in Layout.entries) for (panel in Panel.entries) {
            val at = "${layout.label} ${panel.name.lowercase()}"
            Case(layout, panel).use { case ->
                case.open()
                case.fail()
                assertTrue(headline in case.labels(), "$at: the failure page is drawn: ${case.labels()}")
                assertFalse(case.panelOpen(), "$at: the failure page hides the open panel: ${case.labels()}")
                assertTrue(case.focusedFirstAction(), "$at: focus is on the first action of the failure page: ${case.labels()}")
                case.back()
                assertEquals(1, case.closes, "$at: one Back leaves the player")
            }
        }
    }

    @Test fun tryingAgainAfterTheFailureLeavesNoPanelOpen() {
        for (layout in Layout.entries) for (panel in Panel.entries) {
            val at = "${layout.label} ${panel.name.lowercase()}"
            Case(layout, panel).use { case ->
                case.open()
                case.fail()
                case.click("Try again")
                case.frames(20)
                assertEquals(1, case.tryAgains, "$at: Try again is the page's first action")
                assertNull(case.failure.value, "$at: Try again clears the failure")
                assertFalse(case.panelOpen(), "$at: no panel is open over the loading picture: ${case.labels()}")
                assertFalse(headline in case.labels(), "$at: the failure page is gone: ${case.labels()}")
            }
        }
    }

    @Test fun theNextEpisodeCardStillComesUpAtTheCreditsAfterATryAgain() {
        for (layout in Layout.entries) {
            Case(layout, Panel.Tracks).use { case ->
                case.fail()
                assertTrue(headline in case.labels(), "${layout.label}: the failure page is drawn: ${case.labels()}")
                case.click("Try again")
                assertNull(case.failure.value, "${layout.label}: Try again clears the failure")
                case.progress(CREDITS_START + 10_000)
                assertTrue(case.nextCardShown(), "${layout.label}: the next-episode card comes up at the credits: ${case.labels()}")
            }
        }
    }

    private inner class Case(private val layout: Layout, private val panel: Panel) : AutoCloseable {
        val failure = mutableStateOf<PlaybackFailure?>(null)
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private val input = PlaybackInput("film", "https://media.example/film", durationMillis = LENGTH).also { it.offsets.supports(true, true) }
        private var back: (() -> Unit)? = null
        var closes = 0
        var tryAgains = 0
        private var time = 0L
        private val scene: ImageComposeScene

        init {
            val extras = TvPlaybackExtras(episodes = listOf(current, next), nextEpisode = next, fallbackLabel = "Harbor 720p",
                skips = listOf(TvSkipRange(CREDITS_START, CREDITS_START + 60_000, TvSkipKind.Credits)))
            val tryAgain: () -> Unit = { tryAgains++; failure.value = null }
            val close: () -> Unit = { closes++ }
            val backChanged: ((() -> Unit)?) -> Unit = { back = it }
            scene = uiScene(layout.width, layout.height) {
                ViptvTheme(television = layout.television) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        if (layout.television) TvPlayerScreen(input = input, paused = false, toggle = {}, observe = {}, close = close,
                            title = current, extras = extras, chooseSources = {}, playEpisode = {}, retry = {}, backChanged = backChanged,
                            initialFacts = listOf(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted), PlayerFact.Status("Playing"),
                                PlayerFact.Progress(600_000, LENGTH)), externalFacts = facts, failure = failure.value,
                            failedSource = "Harbor 1080p", tryAgain = tryAgain, surface = { _, _, _, _, _, _ -> })
                        else PlayerScreen(input = input, paused = false, toggle = {}, observe = {}, close = close, title = current,
                            phone = layout.phone, tvExtras = extras, chooseSources = {}, playEpisode = {}, retry = {}, backChanged = backChanged,
                            preview = PlayerFact.Progress(600_000, LENGTH), externalFacts = facts, failure = failure.value,
                            failedSource = "Harbor 1080p", tryAgain = tryAgain, surface = { _, _, _, _, _, _ -> })
                    }
                }
            }
            frames(20)
        }

        fun frames(count: Int) = repeat(count) { scene.renderFrame(time); time += FRAME_NANOS }

        private fun await(what: String, condition: () -> Boolean) {
            repeat(120) { if (condition()) return; frames(1) }
            fail("${layout.label} ${panel.name.lowercase()}: $what did not come: ${labels()}")
        }

        fun open() {
            when (panel) {
                Panel.Tracks -> click(if (layout == Layout.Desktop) "Audio and subtitles" else "Audio & subtitles")
                Panel.Episodes -> click("Episodes")
                Panel.Sync -> {
                    click(if (layout == Layout.Desktop) "Audio and subtitles" else "Audio & subtitles")
                    click("Audio sync")
                }
                Panel.UpNext -> { facts.tryEmit(PlayerFact.Status("Ended")); frames(40) }
            }
            await("the ${panel.name.lowercase()} panel") { panelOpen() }
        }

        fun fail() {
            failure.value = PlaybackFailure.DownloadFailed
            frames(30)
        }

        fun progress(position: Long) {
            assertTrue(facts.tryEmit(PlayerFact.Progress(position, LENGTH)), "the progress fact")
            frames(40)
        }

        fun nextCardShown(): Boolean = if (layout.television) "Play next episode" in labels() else "Up next" in labels()

        fun back() {
            assertNotNull(back, "the player registers a Back handler").invoke()
            frames(20)
        }

        fun click(name: String) {
            fun match(node: SemanticsNode) = node.config.contains(SemanticsActions.OnClick) &&
                (label(node) == name || label(node).startsWith("$name "))
            val frame = scene.clickWhenReady(what = "${layout.label}: a clickable \"$name\"", from = time / FRAME_NANOS) {
                nodes().firstOrNull(::match)
            }
            time = frame * FRAME_NANOS
            frames(20)
        }

        fun panelOpen(): Boolean = when (panel) {
            Panel.Tracks -> nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio and subtitles" }
            Panel.Episodes -> nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Episodes" }
            Panel.Sync -> nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio sync" }
            Panel.UpNext -> if (layout.television) "Play next episode" in labels() else "Up next" in labels()
        }

        fun focusedFirstAction(): Boolean {
            val focused = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
            return focused.any { label(it).contains("Try again") }
        }

        fun labels(): List<String> = nodes().map(::label).filter { it.isNotEmpty() }

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

        override fun close() = scene.close()
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun label(node: SemanticsNode): String = text(node).ifEmpty {
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
    }

    private companion object {
        const val LENGTH = 1_800_000L
        const val CREDITS_START = 1_500_000L
    }
}
