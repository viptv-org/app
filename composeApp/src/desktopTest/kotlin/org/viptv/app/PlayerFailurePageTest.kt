package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerFallbackNotice
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.features.player.incompleteDescription
import org.viptv.app.features.player.notReadyDescription
import org.viptv.app.player.PlayerFact
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PlayerFailurePageTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val title = Card(MediaIdentity("private-movie", "movie", emptyList()), provider_id = "addon:7", title = "A Movie",
        subtitle = "2026 · 1h 52m", badges = emptyList())
    private val source = "LordStreams 1080p"
    private val named = "$source didn’t respond. Choose another source."
    private val decode = "This device can’t decode this stream. Choose another source."

    private class Clicks { var retry = 0; var choose = 0; var close = 0 }

    @Test fun phoneDrawsTheSharedPage() {
        val clicks = Clicks()
        scene(844, 390) { PlayerScreen(null, true, {}, {}, { clicks.close++ }, title, phone = true,
            tvExtras = TvPlaybackExtras(fallbackLabel = "Fixture 1080p"), retry = { clicks.retry++ }, chooseSources = { clicks.choose++ },
            failure = PlaybackFailure.Failed, failedSource = source) }
            .use { scene ->
                assertPage(scene, named, listOf("Try Fixture 1080p", "Choose another source"), back = false)
                click(scene, "Try Fixture 1080p"); click(scene, "Choose another source")
                assertEquals(1, clicks.retry); assertEquals(1, clicks.choose)
            }
    }

    @Test fun desktopDrawsTheSharedPageInsteadOfAnErrorLineOverTheFrame() {
        val clicks = Clicks()
        scene(1440, 900) { PlayerScreen(null, true, {}, {}, { clicks.close++ }, title,
            tvExtras = TvPlaybackExtras(fallbackLabel = "Fixture 1080p"), retry = { clicks.retry++ }, chooseSources = { clicks.choose++ },
            failure = PlaybackFailure.Failed, failedSource = source) }
            .use { scene ->
                assertPage(scene, named, listOf("Try Fixture 1080p", "Choose another source"))
                assertFalse(nodes(scene).any { label(it) in listOf("Play", "Pause", "Close playback", "Audio and subtitles") },
                    "the failure page replaces the controls")
                click(scene, "Try Fixture 1080p"); click(scene, "Choose another source"); click(scene, "Back")
                assertEquals(1, clicks.retry); assertEquals(1, clicks.choose); assertEquals(1, clicks.close)
            }
    }

    @Test fun desktopLocalFailureOffersSameSourceRetryAndSourceSelection() {
        val clicks = Clicks()
        scene(1280, 800) {
            PlayerScreen(null, false, {}, {}, {}, title, retry = { clicks.retry++ }, chooseSources = { clicks.choose++ },
                failure = PlaybackFailure.Failed, failedSource = source, localFailure = true, failurePositionMillis = 72_000)
        }.use { scene ->
            assertPage(scene, "$source didn’t respond. Choose another source to continue from 1:12.",
                listOf("Try again", "Choose source"), headline = "Can’t play this source on this device.")
            click(scene, "Try again")
            click(scene, "Choose source")
            assertEquals(1, clicks.retry)
            assertEquals(1, clicks.choose)
        }
    }

    @Test fun webDrawsTheSharedPageAtBothWidthsWithoutOverflowing() {
        for ((width, height) in listOf(1440 to 900, 390 to 844)) {
            scene(width, height) { PlayerScreen(null, true, {}, {}, {}, title, canvasColor = androidx.compose.ui.graphics.Color.Transparent,
                tvExtras = TvPlaybackExtras(fallbackLabel = "Fixture 1080p"), retry = {}, chooseSources = {},
                failure = PlaybackFailure.Failed, failedSource = source) }
                .use { scene ->
                    assertPage(scene, named, listOf("Try Fixture 1080p", "Choose another source"))
                    nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) }.forEach {
                        assertTrue(it.boundsInRoot.left >= 0 && it.boundsInRoot.right <= width,
                            "$width: \"${label(it)}\" leaves the viewport at ${it.boundsInRoot}")
                    }
                }
        }
    }

    @Test fun desktopDrawsThePageForARendererFailureAndForAnUndecodableStream() {
        for ((fact, description) in listOf(
                PlayerFact.Failed to "$source didn’t respond. Choose another source to continue from 14:02.",
                PlayerFact.Undecodable to "This device can’t decode this stream. Choose another source to continue from 14:02.")) {
            val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
            scene(1440, 900) { PlayerScreen(null, true, {}, {}, {}, title,
                preview = PlayerFact.Progress(842_000, 3_132_000), externalFacts = facts, retry = {}, chooseSources = {},
                failedSource = source) }
                .use { scene ->
                    frames(scene)
                    assertFalse(nodes(scene).any { text(it) == "This source stopped working" }, "$fact: nothing failed yet")
                    assertTrue(facts.tryEmit(fact))
                    frames(scene)
                    assertPage(scene, description, listOf("Retry", "Choose another source"))
                }
        }
    }

    @Test fun televisionDrawsTheSamePage() {
        val clicks = Clicks()
        scene(1920, 1080, television = true) { TvPlayerScreen(null, false, {}, {}, { clicks.close++ }, title,
            TvPlaybackExtras(fallbackLabel = "Fixture 4K"), { clicks.choose++ }, null, { clicks.retry++ }, {}, scene = TvPlayerScene.Error,
            failure = PlaybackFailure.Failed, failedSource = source) }
            .use { scene ->
                assertPage(scene, named, listOf("Try Fixture 4K", "Choose another source"))
                click(scene, "Try Fixture 4K"); click(scene, "Choose another source"); click(scene, "Back")
                assertEquals(1, clicks.retry); assertEquals(1, clicks.choose); assertEquals(1, clicks.close)
            }
    }

    @Test fun televisionKeepsThePageLinesApartAtEveryTextSize() {
        for (fontScale in listOf(1f, 1.3f, 2f)) {
            val at = "TV at text $fontScale"
            scene(1920, 1080, television = true, fontScale = fontScale) {
                TvPlayerScreen(null, false, {}, {}, {}, title, TvPlaybackExtras(fallbackLabel = "Fixture 4K"), {}, null, {}, {},
                    scene = TvPlayerScene.Error, initialFacts = listOf(PlayerFact.Progress(842_000, 3_132_000)),
                    failure = PlaybackFailure.DownloadFailed, failedSource = source, tryAgain = {})
            }.use { scene ->
                frames(scene)
                val headline = nodes(scene).first { text(it) == "This download stopped working" }
                val description = nodes(scene).first { text(it).startsWith("The file on this device") }
                val drawn = mutableListOf<TextLayoutResult>()
                headline.config[SemanticsActions.GetTextLayoutResult].action?.invoke(drawn)
                val lines = drawn.first()
                val box = headline.boundsInRoot
                val drawnBottom = box.top + (box.height + lines.size.height) / 2f
                assertTrue(box.height >= lines.size.height - .5f,
                    "$at: the headline box holds all its lines: box ${box.height}, text ${lines.size.height}")
                assertTrue(description.boundsInRoot.top >= drawnBottom - .5f,
                    "$at: the text under the headline starts below it: headline text ends at $drawnBottom, description at ${description.boundsInRoot.top}")
                assertTrue(box.top >= 0f && box.bottom <= 1080f, "$at: the headline stays on screen: $box")
                assertTrue(description.boundsInRoot.bottom <= 1080f, "$at: the description stays on screen: ${description.boundsInRoot}")
                for (action in listOf("Try again", "Choose another source", "Back")) {
                    val bounds = nodes(scene).first { text(it) == action && it.config.contains(SemanticsActions.OnClick) }.boundsInRoot
                    assertTrue(bounds.top >= description.boundsInRoot.bottom - .5f, "$at: $action sits below the description: $bounds")
                    assertTrue(bounds.left >= 0f && bounds.right <= 1920f && bounds.bottom <= 1080f, "$at: $action stays on screen: $bounds")
                }
            }
        }
    }

    @Test fun everyPlatformWithdrawsTheActionsTheControllerCannotOffer() {
        for (television in listOf(false, true)) {
            scene(if (television) 1920 else 1440, if (television) 1080 else 900, television = television) {
                if (television) TvPlayerScreen(null, false, {}, {}, {}, title, TvPlaybackExtras(), null, null, null, {}, scene = TvPlayerScene.Error,
                    failure = PlaybackFailure.Timeout, failedSource = source)
                else PlayerScreen(null, true, {}, {}, {}, title, failure = PlaybackFailure.Timeout, failedSource = source)
            }.use { scene ->
                assertPage(scene, named, emptyList())
            }
        }
    }

    @Test fun everyPlatformSaysTheSameThingAboutTheSameFailure() {
        for ((cause, position, description) in listOf(
                Triple(PlaybackFailure.Failed, 0L, "$source didn’t respond. Choose another source."),
                Triple(PlaybackFailure.Timeout, 0L, "$source didn’t respond. Choose another source."),
                Triple(PlaybackFailure.Failed, 842_000L, "$source didn’t respond. Choose another source to continue from 14:02."))) {
            val expected = listOf("Back", "Choose another source", description, "This source stopped working", "Try Fixture 1080p")
            for ((name, labels) in failurePages(cause, position)) assertEquals(expected, labels, "$name with $cause at $position")
        }
    }

    @Test fun aDecodeFailureKeepsItsDeviceSentenceOnEveryPlatform() {
        val pages = failurePages(PlaybackFailure.Undecodable, 0L)
        for ((name, labels) in pages) {
            assertTrue("This source stopped working" in labels, "$name: the page headline")
            assertTrue(decode in labels, "$name keeps the shared device-decode sentence; saw $labels")
            assertFalse(labels.any { it.contains("didn’t respond") }, "$name must not blame the source for the device; saw $labels")
            assertFalse(labels.any { it.contains("Dolby Vision") }, "$name must not blame ordinary decode failures on Dolby Vision; saw $labels")
        }
    }

    @Test fun aSourceThatIsNotReadyOffersTryAgainFirstOnEveryPlatform() {
        for (television in listOf(false, true)) for (phone in if (television) listOf(false) else listOf(true, false)) {
            val clicks = Clicks()
            var again = 0
            val description = notReadyDescription(source, 467_000)
            assertEquals("$source is still preparing this video. Try again in a few minutes, or choose another source to continue from 7:47.", description)
            val extras = TvPlaybackExtras(fallbackLabel = "Fixture 1080p", failureDescription = description)
            val (width, height) = if (television) 1920 to 1080 else if (phone) 390 to 844 else 1440 to 900
            scene(width, height, television = television) {
                if (television) TvPlayerScreen(null, false, {}, {}, { clicks.close++ }, title, extras, { clicks.choose++ }, null, { clicks.retry++ }, {},
                    scene = TvPlayerScene.Error, failure = PlaybackFailure.NotReady, failedSource = source, tryAgain = { again++ })
                else PlayerScreen(null, true, {}, {}, { clicks.close++ }, title, phone = phone, tvExtras = extras, retry = { clicks.retry++ },
                    chooseSources = { clicks.choose++ }, failure = PlaybackFailure.NotReady, failedSource = source, tryAgain = { again++ })
            }.use { scene ->
                assertPage(scene, description, listOf("Try again", "Choose another source"), back = !phone, headline = "This source isn’t ready yet")
                assertFalse(nodes(scene).any { text(it) == "Try Fixture 1080p" }, "Try again stays on the source the person picked")
                click(scene, "Try again"); click(scene, "Choose another source")
                scene.clickWhenReady(what = "Back, an arrow in the phone's header") {
                    nodes(scene).firstOrNull { label(it) == "Back" && it.config.contains(SemanticsActions.OnClick) }
                }
                assertEquals(listOf(1, 1, 1, 0), listOf(again, clicks.choose, clicks.close, clicks.retry))
            }
        }
        assertEquals("$source is still preparing this video. Try again in a few minutes, or choose another source.", notReadyDescription(source, 0))
    }

    @Test fun aSlowDeviceAndABrokenDownloadOfferTryAgainFirstOnEveryPlatform() {
        for ((cause, headline, description) in listOf(
                Triple(PlaybackFailure.DeviceStalled, "This device couldn’t show the video",
                    "This device had trouble playing the video. Try again, or choose a source in lower quality"),
                Triple(PlaybackFailure.DownloadFailed, "This download stopped working",
                    "The file on this device didn’t play. Try again, or choose another source"))) {
            for ((position, end) in listOf(0L to ".", 842_000L to " to continue from 14:02."))
                for ((name, labels) in failurePages(cause, position, tryAgain = {}))
                    assertEquals(listOf("Back", "Choose another source", description + end, headline, "Try again").sorted(), labels, "$name with $cause at $position")
        }
    }

    @Test fun aFilmTheServerCouldNotOpenAgainOffersTryAgainFirstOnEveryPlatform() {
        val description = "Playback capacity is currently full. Try again, or choose another source to continue from 14:02."
        for ((name, labels) in failurePages(PlaybackFailure.NotReopened, 842_000, tryAgain = {}, description = description))
            assertEquals(listOf("Back", "Choose another source", description, "This source stopped working", "Try again").sorted(), labels, name)
    }

    @Test fun aCutDownloadOffersAnotherSourceAndBackOnEveryPlatform() {
        for ((offline, description) in listOf(
                true to "The file on this device ends at 1:48:00. Download it again when you’re connected.",
                false to "The file on this device ends at 1:48:00. Download it again, or choose another source.")) {
            assertEquals(description, incompleteDescription(6_480_000, offline))
            val pages = failurePages(PlaybackFailure.DownloadIncomplete, 6_480_000, tryAgain = {}, description = description)
            for ((name, labels) in pages)
                assertEquals(listOf("Back", "Choose another source", description, "This download is incomplete").sorted(), labels, "$name, offline $offline")
        }
    }

    private fun failurePages(cause: PlaybackFailure, position: Long, tryAgain: (() -> Unit)? = null,
        description: String? = null): Map<String, List<String>> {
        val extras = TvPlaybackExtras(fallbackLabel = "Fixture 1080p", failureDescription = description)
        fun pointer(phone: Boolean, web: Boolean = false) = pageLabels(if (phone) 844 else 1440, if (phone) 390 else 900) {
            PlayerScreen(null, true, {}, {}, {}, null, phone = phone,
                canvasColor = if (web) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color.Black,
                preview = PlayerFact.Progress(position, 3_132_000), tvExtras = extras,
                retry = {}, chooseSources = {}, failure = cause, failedSource = source, tryAgain = tryAgain)
        }
        return mapOf(
            "phone" to pointer(phone = true),
            "desktop" to pointer(phone = false),
            "web" to pointer(phone = false, web = true),
            "television" to pageLabels(1920, 1080, television = true) { TvPlayerScreen(null, false, {}, {}, {}, null,
                extras, {}, null, {}, {}, initialFacts = listOf(PlayerFact.Progress(position, 3_132_000)),
                failure = cause, failedSource = source, tryAgain = tryAgain) },
        )
    }

    private fun pageLabels(width: Int, height: Int, television: Boolean = false, content: @androidx.compose.runtime.Composable () -> Unit): List<String> =
        scene(width, height, television = television, content = content).use { scene ->
            frames(scene)
            nodes(scene).map(::label).filter { it.isNotEmpty() }.distinct().sorted()
        }

    @Test fun theBestMatchFallbackDrawsTheSamePageWithStop() {
        for (television in listOf(false, true)) {
            for (phone in if (television) listOf(false) else listOf(true, false)) {
                var stopped = 0
                val notice = PlayerFallbackNotice("This source could not play. Trying the next best source…", "Source b", "1080p · WEB-DL · addon:b")
                scene(if (television) 1920 else 1440, if (television) 1080 else 900, television = television) {
                    if (television) TvPlayerScreen(null, false, {}, {}, {}, title, TvPlaybackExtras(), null, null, null, {},
                        fallback = notice, stopFallback = { stopped++ }, scene = TvPlayerScene.Error)
                    else PlayerScreen(null, true, {}, {}, {}, title, phone = phone, fallback = notice,
                        stopFallback = { stopped++ }, failure = PlaybackFailure.Failed)
                }.use { scene ->
                    frames(scene)
                    val texts = nodes(scene).map(::text)
                    assertTrue("This source could not play. Trying the next best source…" in texts, "the notice is the page's headline; saw $texts")
                    assertTrue(texts.any { it.contains("Source b") }, "the next source's facts follow it; saw $texts")
                    assertFalse("This source stopped working" in texts, "the page waits for Stop before the failure copy")
                    assertFalse(nodes(scene).any { text(it) == "Back" }, "the fallback notice has no Back")
                    click(scene, "Stop")
                    assertEquals(1, stopped)
                }
            }
        }
    }

    @Test fun liveChannelFailureUsesLiveCopyWithoutAContinueClock() {
        val liveTitle = Card(MediaIdentity("bbc-news", "channel", emptyList()), provider_id = "xtream:1", title = "BBC News", badges = emptyList())
        val expectedDescription = "$source didn’t respond. Try again or choose another source."
        val layouts = listOf(
            "phone" to pageLabels(844, 390) {
                PlayerScreen(null, true, {}, {}, {}, liveTitle, phone = true,
                    preview = PlayerFact.Progress(842_000, null), tvExtras = TvPlaybackExtras(fallbackLabel = "Backup HD"),
                    retry = {}, chooseSources = {}, failure = PlaybackFailure.Failed, failedSource = source)
            },
            "desktop" to pageLabels(1440, 900) {
                PlayerScreen(null, true, {}, {}, {}, liveTitle, phone = false,
                    preview = PlayerFact.Progress(842_000, null), tvExtras = TvPlaybackExtras(fallbackLabel = "Backup HD"),
                    retry = {}, chooseSources = {}, failure = PlaybackFailure.Failed, failedSource = source)
            },
            "web" to pageLabels(1440, 900) {
                PlayerScreen(null, true, {}, {}, {}, liveTitle, canvasColor = androidx.compose.ui.graphics.Color.Transparent,
                    preview = PlayerFact.Progress(842_000, null), tvExtras = TvPlaybackExtras(fallbackLabel = "Backup HD"),
                    retry = {}, chooseSources = {}, failure = PlaybackFailure.Failed, failedSource = source)
            },
            "television" to pageLabels(1920, 1080, television = true) {
                TvPlayerScreen(null, false, {}, {}, {}, liveTitle,
                    TvPlaybackExtras(fallbackLabel = "Backup HD"), {}, null, {}, {},
                    initialFacts = listOf(PlayerFact.Progress(842_000, null)),
                    failure = PlaybackFailure.Failed, failedSource = source)
            },
        )
        for ((name, labels) in layouts) {
            assertTrue("Can’t play this channel" in labels, "$name: live headline; saw $labels")
            assertTrue(expectedDescription in labels, "$name: live description; saw $labels")
            assertFalse(labels.any { it.contains("to continue from") }, "$name must never show a resume clock for live: $labels")
            assertFalse("This source stopped working" in labels, "$name uses live headline: $labels")
        }
    }

    private fun assertPage(scene: ImageComposeScene, description: String, actions: List<String>, back: Boolean = true,
        headline: String = "This source stopped working") {
        frames(scene)
        val texts = nodes(scene).map(::text)
        assertTrue(headline in texts, "the page headline is drawn; saw $texts")
        assertTrue(description in texts, "the page explains the failure; saw $texts")
        for (action in actions) assertNotNull(nodes(scene).firstOrNull {
            text(it) == action && it.config.contains(SemanticsActions.OnClick) }, "no \"$action\" action; saw $texts")
        assertEquals(back, nodes(scene).any { text(it) == "Back" && it.config.contains(SemanticsActions.OnClick) }, "the Back action")
    }

    private fun scene(width: Int, height: Int, television: Boolean = false,
        fontScale: Float = 1f, content: @androidx.compose.runtime.Composable () -> Unit): ImageComposeScene {
        val body: @androidx.compose.runtime.Composable () -> Unit = { ViptvTheme(television = television) {
            Box(Modifier.fillMaxSize().background(Palette.background)) { content() }
        } }
        return uiScene(width, height, Density(1f, fontScale), content = body)
    }

    private fun frames(scene: ImageComposeScene, count: Int = 20) {
        var time = 0L
        repeat(count) { scene.renderFrame(time); time += 16_666_667L }
    }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun label(node: SemanticsNode) = text(node).ifEmpty {
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() }
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") {
            nodes(scene).firstOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        }
    }
    private inline fun <T> ImageComposeScene.use(block: (ImageComposeScene) -> T): T = try { block(this) } finally { close() }
}
