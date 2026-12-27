package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.SpeedPick
import org.viptv.app.state.playerScreenKey
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PlaybackSpeedUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun theSpeedButtonStartsAtTheChosenSpeedAndIgnoresThePlayersFirstReport() {
        val input = PlaybackInput("speed", "file:///speed.mkv").apply { speedPick = SpeedPick().apply { choose(1.5) } }
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        val scene = uiScene(1280, 800) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(input, false, {}, {}, {}, title = Card(MediaIdentity("speed", "movie", emptyList()), provider_id = "test", title = "Speed", badges = emptyList()),
                    canvasColor = Color.Transparent, externalFacts = facts, playbackKey = playerScreenKey("speed", null),
                    surface = { _, _, _, _, _, _ -> })
            }
        } }
        try {
            val frame = scene.renderUntil(what = "the speed button at the chosen speed") { scene.hasText("1.5×") }
            assertTrue(facts.tryEmit(PlayerFact.Properties(0.42f, 1.0, 1f)))
            repeat(10) { scene.renderFrame((frame + it + 1) * FRAME_NANOS) }
            assertEquals(0.42f, input.initialVolume, "the player's report reached the screen")
            assertTrue(scene.hasText("1.5×"), "the player's first report of 1x does not overwrite the chosen speed")
        } finally { scene.close() }
    }

    private fun androidx.compose.ui.ImageComposeScene.hasText(value: String) =
        semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } == value
        }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
