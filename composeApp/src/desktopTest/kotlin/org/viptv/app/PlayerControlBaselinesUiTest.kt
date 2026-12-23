package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.PlayerSkippedNotice
import org.viptv.app.features.player.TvNextEpisode
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.PlayerFact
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

    @Test fun tvNextEpisodeTextOnlyActionsSharePlayNextEpisodeBaseline() {
        for (ended in listOf(false, true)) {
            val scene = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) { TvNextEpisode(episode(1), episode(2), 1f, {}, {}, ended = ended) }
            } }
            scene.use {
                frames(scene, 40)
                assertSharedBaseline(scene, "tv ${if (ended) "ended" else "credits"}", "Play next episode",
                    if (ended) "Back to details" else "Keep watching credits")
            }
        }
    }

    @Test fun theSkippedNoticeUndoKeepsTheLabelBaseline() {
        for ((fontScale, scale) in scales) {
            val scene = ImageComposeScene(844, 390, Density(1f, fontScale)) { ViptvTheme {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerSkippedNotice(TvSkipRange(0, 10_000, TvSkipKind.Intro), WindowInsets(0), 24.dp) {}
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
        ImageComposeScene((layout.width * density).toInt(), (layout.height * density).toInt(), Density(density, fontScale)) {
            ViptvTheme(pointer = !layout.phone) {
                val facts = MutableStateFlow<PlayerFact>(PlayerFact.Progress(842_000, 3_132_000))
                PlayerScreen(null, true, {}, {}, {}, title = episode(1), phone = layout.phone, preview = PlayerFact.Progress(842_000, 3_132_000),
                    tvExtras = TvPlaybackExtras(episodes = listOf(episode(1)), nextEpisode = episode(2)), playEpisode = {}, chooseSources = {},
                    externalFacts = facts, canvasColor = Palette.background, toggleFullscreen = {})
            }
        }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }

    private fun baselineOf(scene: ImageComposeScene, label: String): Float {
        val node = assertNotNull(nodes(scene).firstOrNull {
            it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { part -> part.text } == label
        }, "No text \"$label\"")
        val results = mutableListOf<TextLayoutResult>()
        assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult), "\"$label\" has no text layout").action!!.invoke(results)
        return node.boundsInRoot.top + results.single().firstBaseline
    }

    private fun assertSharedBaseline(scene: ImageComposeScene, at: String, vararg labels: String) {
        val drawn = labels.map { it to baselineOf(scene, it) }
        for ((label, baseline) in drawn.drop(1)) {
            assertTrue(abs(baseline - drawn.first().second) <= 0.25f,
                "$at: '$label' baseline $baseline differs from '${drawn.first().first}' ${drawn.first().second} ($drawn)")
        }
    }

    private fun frames(scene: ImageComposeScene, count: Int = 20) = repeat(count) { scene.render(it * 16_666_667L).close() }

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

    private inline fun <T> ImageComposeScene.use(block: (ImageComposeScene) -> T): T = try { block(this) } finally { close() }
}
