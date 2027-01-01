package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.components.TvActionPadding
import org.viptv.app.features.player.NextEpisodeCountdown
import org.viptv.app.features.player.PLAYER_SETTINGS_LINK
import org.viptv.app.features.player.PlaybackEndDetailsLabel
import org.viptv.app.features.player.PlaybackEndMoreLikeThisLabel
import org.viptv.app.features.player.PlaybackEndPanel
import org.viptv.app.features.player.PlaybackEndReplayLabel
import org.viptv.app.features.player.PlaybackSyncOverlay
import org.viptv.app.features.player.PlayerFailureAction
import org.viptv.app.features.player.PlayerFailurePage
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.PlayerSkippedNotice
import org.viptv.app.features.player.SkipRun
import org.viptv.app.features.player.SyncKind
import org.viptv.app.features.player.TvNextEpisode
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlaybackTrackPicker
import org.viptv.app.features.player.TvPlayerControls
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.features.player.TvAudioNotice
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipPrompt
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.features.player.TvSkippedNotice
import org.viptv.app.features.player.TvSlateNotice
import org.viptv.app.features.player.TvStillWatching
import org.viptv.app.features.player.chooseSourceAction
import org.viptv.app.features.player.tvEndStyle
import org.viptv.app.features.player.tvFailureStyle
import org.viptv.app.player.PlaybackOffsets
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.SubtitleSyncSession
import org.viptv.app.player.TimingOffsets
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin

@OptIn(ExperimentalComposeUiApi::class)
class PlayerControlBaselinesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val parent = MediaIdentity("private-show", "series", emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("private-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 52), provider_id = "addon:7", title = "Episode $number", badges = emptyList(),
        parent_identity = parent, metadata_origin = origin)

    private class Layout(val name: String, val width: Int, val height: Int, val phone: Boolean)
    private val phoneLayouts = listOf(
        Layout("phone-390x844", 390, 844, true),
        Layout("phone-844x390", 844, 390, true),
        Layout("phone-568x320", 568, 320, true),
    )
    private val tabletLayouts = listOf(
        Layout("tablet-820x1180", 820, 1180, false),
        Layout("tablet-1180x820", 1180, 820, false),
    )
    private val desktopLayouts = listOf(
        Layout("desktop-1280", 1280, 900, false),
        Layout("desktop-1440", 1440, 900, false),
    )
    private val scales = listOf(1f to "default", 1.3f to "large")
    private val tvScales = listOf(1f to "default", 1.15f to "large", 1.3f to "larger")

    @Test fun speedLockAndFitFillShareOneBaselineOnEveryPhoneLayout() {
        for ((fontScale, scale) in scales) for (layout in phoneLayouts) {
            playerScene(layout, fontScale).use { scene ->
                frames(scene)
                val at = "${layout.name} $scale"
                assertSharedBaseline(scene, at, "1×", "Lock", "Fit")
                click(scene, "Fill video")
                frames(scene)
                assertSharedBaseline(scene, "$at fill", "1×", "Lock", "Fill")
            }
        }
    }

    @Test fun speedAndFitFillShareOneBaselineOnEveryTabletLayout() {
        for ((fontScale, scale) in scales) for (layout in tabletLayouts) {
            playerScene(layout, fontScale).use { scene ->
                frames(scene)
                val at = "${layout.name} $scale"
                assertSharedBaseline(scene, at, "1×", "Fit", "Streams")
                click(scene, "Fill video")
                frames(scene)
                assertSharedBaseline(scene, "$at fill", "1×", "Fill", "Streams")
            }
        }
    }

    @Test fun theWideDesktopToolsRowKeepsEveryLabelOnOneBaseline() {
        for ((fontScale, scale) in scales) for (layout in desktopLayouts) {
            playerScene(layout, fontScale).use { scene ->
                frames(scene)
                val at = "${layout.name} $scale"
                assertSharedBaseline(scene, at, "Episodes", "Streams", "1×", "Fit")
                click(scene, "Fill video")
                frames(scene)
                assertSharedBaseline(scene, "$at fill", "Episodes", "Streams", "1×", "Fill")
            }
        }
    }

    @Test fun tvNextEpisodeActionsKeepOneLineAndOneBaselineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) for (ended in listOf(false, true)) {
            tvScene(fontScale) { TvNextEpisode(episode(1), episode(2), 1f, {}, {}, ended = ended) }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "next episode ${if (ended) "ended" else "credits"} $scale", "Play next episode",
                    if (ended) "Back to details" else "Keep watching credits")
            }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test fun tvNextEpisodeCountdownNeverMovesTheColumnOrItsActions() {
        for ((fontScale, scale) in tvScales) {
            val countdown = NextEpisodeCountdown(10_000)
            tvScene(fontScale) {
                LaunchedEffect(countdown) { countdown.run({ withFrameNanos { it / 1_000_000 } }) {} }
                TvNextEpisode(episode(1), episode(2), 1f, {}, {}, countdown = countdown, reduceMotion = true)
            }.use { scene ->
                val labels = LinkedHashSet<String>()
                val shots = mutableListOf<String>()
                fun shot(nanos: Long) {
                    scene.renderFrame(nanos)
                    labels += nextEpisodePrimaryLabel(scene)
                    shots += nextEpisodeSnapshot(scene)
                }
                var second = 0L
                while (second <= 9L) {
                    shot(second * 1_000_000_000L)
                    shot(second * 1_000_000_000L + 16_666_667L)
                    second++
                }
                scene.sendKeyEvent(KeyEvent(Key.MediaPlayPause, KeyEventType.KeyDown))
                shot(9_500_000_000L)
                shot(9_600_000_000L)
                assertEquals(((10 downTo 1).map { "Next episode in $it" } + "Play next episode").toSet(), labels, "countdown labels at $scale")
                for (shot in shots) assertEquals(shots.first(), shot, "next episode bounds moved at $scale")
            }
        }
    }

    @Test fun tvSkipActionsKeepOneLineAtEveryTvTextSize() {
        val recapAndIntro = listOf(TvSkipKind.Recap, TvSkipKind.Intro)
        for ((fontScale, scale) in tvScales) for (kinds in TvSkipKind.entries.map(::listOf) + listOf(recapAndIntro)) {
            val run = SkipRun(kinds.map { TvSkipRange(0, 10_000, it) })
            val names = kinds.joinToString(" and ") { it.name.lowercase() }
            tvScene(fontScale) { TvSkipPrompt(run, 0, 1f) {} }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "skip $names $scale", "Skip $names")
            }
            tvScene(fontScale) { TvSkippedNotice(run, 1f) {} }.use { scene ->
                frames(scene, 40)
                assertTvLabel(scene, "skipped $names $scale", "Skipped $names")
                assertTvActionRow(scene, "skipped $names $scale", "Undo")
            }
        }
    }

    @Test fun tvEndPanelActionsKeepOneLineAndOneBaselineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) {
            tvScene(fontScale) {
                PlaybackEndPanel(tvEndStyle(1f), episode(1), replay = {}, backToDetails = {}, moreLikeThis = {})
            }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "end panel $scale", PlaybackEndReplayLabel, PlaybackEndDetailsLabel, PlaybackEndMoreLikeThisLabel)
            }
        }
    }

    @Test fun tvStillWatchingActionsKeepOneLineAndOneBaselineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) {
            tvScene(fontScale) { TvStillWatching("Episode 1", episode(2), 1f, {}, {}) }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "still watching $scale", "Continue watching", "Back to the show")
            }
        }
    }

    @Test fun tvFailureActionsKeepOneLineAndOneBaselineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) {
            tvScene(fontScale) {
                PlayerFailurePage(tvFailureStyle(1f), "Can’t play this title", primary = PlayerFailureAction("Try again", null, {}),
                    choose = chooseSourceAction {}, back = {})
            }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "failure page $scale", "Try again", "Choose another source", "Back")
            }
        }
    }

    @Test fun tvPlayerPillsKeepOneLineAndOneBaselineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) {
            tvScene(fontScale) {
                val title = episode(1)
                val state = remember { TvPlayerState(null, emptyList(), TvPlayerScene.Controls, title).apply { duration = 3_132_000 } }
                TvPlayerControls(state, title, TvPlaybackExtras(sourceQuality = "2160p", endTime = "11:42 PM", episodes = listOf(title),
                    nextEpisode = episode(2)), 1f, remember { FocusRequester() }, remember { FocusRequester() }, remember { FocusRequester() },
                    paused = false, toggle = {}, previewCommand = null, chooseSources = {}, playEpisode = {})
            }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "player pills $scale", "Pause", "Episodes", "Audio & subtitles", "Source · 2160p", "Next episode")
            }
        }
    }

    @Test fun tvNoticeActionsKeepOneLineAndOneBaselineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) {
            tvScene(fontScale) {
                TvSlateNotice("Addon", 1f, {}, {}, remember { FocusRequester() }, remember { FocusRequester() })
            }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "slate notice $scale", "Configure source", "Choose another source")
            }
            tvScene(fontScale) { TvAudioNotice("This source has no audio.", 1f, {}, remember { FocusRequester() }) }.use { scene ->
                frames(scene, 40)
                assertTvActionRow(scene, "audio notice $scale", "Next source")
            }
            tvScene(fontScale) {
                PlaybackSyncOverlay(SyncKind.Audio, remember { PlaybackOffsets(TimingOffsets(audioUs = 300_000), SubtitleSyncSession()) },
                    {}, tv = true)
            }.use { scene ->
                frames(scene, 40)
                assertTvLabel(scene, "sync overlay $scale", "Reset")
            }
        }
    }

    @Test fun tvTrackPickerActionsKeepOneLineAtEveryTvTextSize() {
        for ((fontScale, scale) in tvScales) {
            tvScene(fontScale) {
                TvPlaybackTrackPicker(PlaybackTracks(audio = listOf(PlaybackTrack(1, "English", true, "en")),
                    subtitles = listOf(PlaybackTrack(-1, "English", true, "en"))), ProfilePreferences(), {}, 1f, {}, {}, dismissChanged = {}, openSettings = {})
            }.use { scene ->
                frames(scene, 40)
                for (label in listOf("Off", PLAYER_SETTINGS_LINK))
                    assertTvLabel(scene, "track picker $scale", label, inset = TvSheetInset)
                for ((name, value) in listOf("Size" to "Medium", "Text colour" to "White")) {
                    val title = assertTvLabel(scene, "track picker $scale", name, inset = TvSheetInset)
                    val selected = assertTvLabel(scene, "track picker $scale", value, inset = TvSheetInset)
                    assertTrue(title.clickable && selected.clickable)
                    assertEquals(title.action, selected.action)
                    assertTrue(title.bounds.bottom <= selected.bounds.top, "$name overlaps $value at $scale")
                }
            }
        }
    }

    @Test fun theSkippedNoticeUndoKeepsTheLabelBaseline() {
        for ((fontScale, scale) in scales) {
            val scene = uiScene(844, 390, Density(1f, fontScale)) { ViptvTheme {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerSkippedNotice(SkipRun(listOf(TvSkipRange(0, 10_000, TvSkipKind.Intro))), WindowInsets(0), 24.dp) {}
                }
            } }
            scene.use {
                frames(scene)
                assertSharedBaseline(scene, "skipped notice $scale", "Skipped intro", "Undo")
            }
        }
    }

    @Test fun capturesEveryPhoneLayout() {
        val dir = System.getenv("VIPTV_PLAYER_BASELINE_CAPTURE_DIR") ?: return
        for ((fontScale, scale) in scales) for (layout in phoneLayouts) {
            playerScene(layout, fontScale, density = 2f).use { scene ->
                frames(scene)
                capture(scene, File(dir, "${layout.width}x${layout.height}-$scale.png"))
            }
        }
    }

    private fun playerScene(layout: Layout, fontScale: Float, density: Float = 1f): ImageComposeScene =
        uiScene((layout.width * density).toInt(), (layout.height * density).toInt(), Density(density, fontScale)) {
            ViptvTheme(pointer = !layout.phone) {
                val facts = MutableStateFlow<PlayerFact>(PlayerFact.Progress(842_000, 3_132_000))
                PlayerScreen(null, true, {}, {}, {}, title = episode(1), phone = layout.phone, preview = PlayerFact.Progress(842_000, 3_132_000),
                    tvExtras = TvPlaybackExtras(episodes = listOf(episode(1)), nextEpisode = episode(2)), playEpisode = {}, chooseSources = {},
                    externalFacts = facts, canvasColor = Palette.background, toggleFullscreen = {})
            }
        }

    private fun tvScene(fontScale: Float, content: @Composable BoxScope.() -> Unit): ImageComposeScene =
        uiScene(TvWidth, TvHeight, Density(1f, fontScale)) {
            ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background), content = content) }
        }

    private fun labelText(node: SemanticsNode) =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { part -> part.text }

    private fun nextEpisodePrimaryLabel(scene: ImageComposeScene): String {
        val match = nodes(scene).mapNotNull(::labelText).first { it == "Play next episode" || it.startsWith("Next episode in ") }
        return match
    }

    private fun nextEpisodeSnapshot(scene: ImageComposeScene): String {
        val title = drawnLabel(scene, "2. Episode 2").bounds
        val primary = nodes(scene).first { labelText(it) == nextEpisodePrimaryLabel(scene) }
            .let { node -> generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }.boundsInRoot }
        val secondary = drawnLabel(scene, "Keep watching credits").action
        val column = generateSequence(nodes(scene).first { labelText(it) == "Next episode" }) { it.parent }
            .first { it.boundsInRoot.height < TvHeight.toFloat() }.boundsInRoot
        return "title=$title primary=$primary secondary=$secondary column=$column"
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }

    private class DrawnLabel(val bounds: Rect, val action: Rect, val layout: TextLayoutResult, val clickable: Boolean, val ownAction: Boolean) {
        val baseline: Float get() = bounds.top + layout.firstBaseline
        val leftGap: Float get() = if (ownAction) (bounds.width - layout.size.width) / 2f else bounds.left - action.left
        val rightGap: Float get() = if (ownAction) (bounds.width - layout.size.width) / 2f else action.right - bounds.right
    }

    private fun drawnLabel(scene: ImageComposeScene, label: String): DrawnLabel {
        val node = assertNotNull(nodes(scene).firstOrNull {
            it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { part -> part.text } == label
        }, "No text \"$label\"")
        val results = mutableListOf<TextLayoutResult>()
        assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult), "\"$label\" has no text layout").action!!.invoke(results)
        val owner = generateSequence(node) { it.parent }.firstOrNull { it.config.contains(SemanticsActions.OnClick) }
        return DrawnLabel(node.boundsInRoot, owner?.boundsInRoot ?: node.boundsInRoot, results.single(), owner != null, owner === node)
    }

    private fun TextLayoutResult.ellipsized() = (0 until lineCount).any { isLineEllipsized(it) } || multiParagraph.didExceedMaxLines

    private fun Rect.holds(other: Rect) = other.left >= left - .5f && other.right <= right + .5f && other.top >= top - .5f && other.bottom <= bottom + .5f

    private fun assertTvLabel(scene: ImageComposeScene, at: String, label: String, inset: Float = TvSafeInset): DrawnLabel {
        val drawn = drawnLabel(scene, label)
        assertTrue(drawn.layout.lineCount == 1, "$at: '$label' wraps over ${drawn.layout.lineCount} lines")
        assertTrue(!drawn.layout.ellipsized(), "$at: '$label' ends in an ellipsis")
        assertTrue(!drawn.layout.didOverflowHeight,
            "$at: '$label' is clipped from its ${drawn.bounds.width}x${drawn.bounds.height} box")
        assertTrue(drawn.bounds.width + 1f >= drawn.layout.multiParagraph.intrinsics.maxIntrinsicWidth,
            "$at: '$label' is squeezed to ${drawn.bounds.width} wide, needs ${drawn.layout.multiParagraph.intrinsics.maxIntrinsicWidth}")
        assertTrue(drawn.action.holds(drawn.bounds), "$at: '$label' at ${drawn.bounds} spills out of its action ${drawn.action}")
        assertTrue(drawn.action.left >= inset - .5f && drawn.action.right <= TvWidth - inset + .5f,
            "$at: '$label' action ${drawn.action} leaves the TV safe area")
        if (drawn.clickable) {
            val padding = TvActionPadding.value
            assertTrue(drawn.leftGap >= padding - .5f, "$at: '$label' is ${drawn.leftGap} from its button's left edge, under the $padding padding")
            assertTrue(drawn.rightGap >= padding - .5f, "$at: '$label' is ${drawn.rightGap} from its button's right edge, under the $padding padding")
        }
        return drawn
    }

    private fun assertTvActionRow(scene: ImageComposeScene, at: String, vararg labels: String, inset: Float = TvSafeInset) {
        val actions = labels.map { it to assertTvLabel(scene, at, it, inset) }
        for ((label, action) in actions.drop(1)) {
            assertTrue(abs(action.baseline - actions.first().second.baseline) <= 0.25f,
                "$at: '$label' baseline ${action.baseline} differs from '${actions.first().first}' ${actions.first().second.baseline}")
            assertTrue(abs(action.action.height - actions.first().second.action.height) <= .5f,
                "$at: '$label' is ${action.action.height} high beside '${actions.first().first}' at ${actions.first().second.action.height}")
        }
    }

    private fun assertSharedBaseline(scene: ImageComposeScene, at: String, vararg labels: String) {
        val drawn = labels.map { it to drawnLabel(scene, it).baseline }
        for ((label, baseline) in drawn.drop(1)) {
            assertTrue(abs(baseline - drawn.first().second) <= 0.25f,
                "$at: '$label' baseline $baseline differs from '${drawn.first().first}' ${drawn.first().second} ($drawn)")
        }
    }

    private fun frames(scene: ImageComposeScene, count: Int = 20) = repeat(count) { scene.renderFrame(it * 16_666_667L) }

    private fun click(scene: ImageComposeScene, action: String) {
        scene.clickWhenReady(what = "a clickable '$action'") {
            scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.firstOrNull {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d == action } == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
        }
    }

    private fun capture(scene: ImageComposeScene, file: File) {
        file.parentFile?.mkdirs()
        scene.render(1_000_000_000L).use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }
    }

    private companion object {
        const val TvWidth = 1920
        const val TvHeight = 1080
        const val TvSafeInset = 96f
        const val TvSheetInset = 76f
    }

    private inline fun <T> ImageComposeScene.use(block: (ImageComposeScene) -> T): T = try { block(this) } finally { close() }
}
