package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.LocalPlayerAirPlay
import org.viptv.app.player.PlayerAirPlay
import org.viptv.app.player.PlayerFact
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class AirPlayButtonUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val parent = MediaIdentity("private-show", "series", emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("private-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 52), provider_id = "addon:7", title = "The Long Road Home", badges = emptyList(),
        parent_identity = parent, metadata_origin = origin)

    private fun scene(width: Int, height: Int, available: Boolean, active: Boolean, notice: String? = null): Pair<ImageComposeScene, PlayerAirPlay> {
        val airPlay = PlayerAirPlay().apply {
            this.available = available
            this.active = active
            this.notice = notice
        }
        val scene = uiScene(width, height) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalPlayerAirPlay provides airPlay) {
                    PlayerScreen(null, true, {}, {}, {}, title = episode(24), phone = false,
                        preview = PlayerFact.Progress(842_000, 3_132_000), chooseSources = {},
                        tvExtras = TvPlaybackExtras(episodes = listOf(episode(24), episode(25)), nextEpisode = episode(25)),
                        playEpisode = {}, controlInsets = WindowInsets(0, 0, 0, 0))
                }
            }
        } }
        var time = 0L
        repeat(20) { scene.renderFrame(time); time += 16_666_667L }
        return scene to airPlay
    }

    private fun controls(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        .filter { it.config.contains(SemanticsActions.OnClick) }
    private fun airPlayControl(scene: ImageComposeScene) = controls(scene).firstOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("AirPlay") == true
    }

    @Test fun theAirPlayButtonSitsInThePlayerControlsOnWideAndNarrowWindows() {
        for ((width, height) in listOf(1280 to 720, 390 to 844)) {
            val (scene, airPlay) = scene(width, height, available = true, active = false)
            try {
                val node = assertNotNull(airPlayControl(scene), "$width×$height: no AirPlay button in the player controls")
                val bounds = node.boundsInRoot
                assertTrue(bounds.left >= -1f && bounds.right <= width + 1f && bounds.top >= -1f && bounds.bottom <= height + 1f,
                    "$width×$height: the AirPlay button at $bounds leaves the window")
                assertTrue(bounds.width >= 40f && bounds.height >= 40f, "$width×$height: the AirPlay target is ${bounds.width}×${bounds.height}")
                var picked = 0
                airPlay.choose = { picked++ }
                node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                assertEquals(1, picked, "$width×$height: pressing the button opens the picker")
            } finally { scene.close() }
        }
    }

    @Test fun theAirPlayButtonIsHiddenUntilATargetIsAvailable() {
        val (scene, _) = scene(1280, 720, available = false, active = false)
        try { assertNull(airPlayControl(scene), "an unavailable AirPlay target draws no button") } finally { scene.close() }
    }

    @Test fun theFailureNoticeUsesTheExistingPlayerNotice() {
        val (scene, airPlay) = scene(1280, 720, available = true, active = false, notice = "Couldn't play on the TV. Playing here.")
        try {
            val texts = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            assertTrue(texts.any { it.contains("Couldn't play on the TV. Playing here.") }, "the failure notice appears in the player pill; saw $texts")
        } finally { scene.close() }
    }

    @Test fun capturesTheButtonAndActiveStateOnWideAndNarrowWindows() {
        val dir = System.getenv("VIPTV_AIRPLAY_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for ((label, size) in listOf("wide" to (1280 to 720), "narrow" to (390 to 844))) {
            for (active in listOf(false, true)) {
                val (scene, _) = scene(size.first, size.second, available = true, active = active)
                try {
                    scene.render(1_000_000_000L).use { image ->
                        image.encodeToData()!!.use { data ->
                            File(dir, "airplay-$label-${if (active) "active" else "available"}.png").writeBytes(data.bytes)
                        }
                    }
                } finally { scene.close() }
            }
        }
    }
}
