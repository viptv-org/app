package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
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

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PlaybackSpeedUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun theSpeedButtonStartsAtTheChosenSpeedAndIgnoresThePlayersFirstReport() {
        val input = PlaybackInput("speed", "file:///speed.mkv").apply { speedPick = SpeedPick().apply { choose(1.5) } }
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        var time = 0L
        val scene = ImageComposeScene(1280, 800, Density(1f)) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(input, false, {}, {}, {}, title = Card(MediaIdentity("speed", "movie", emptyList()), provider_id = "test", title = "Speed", badges = emptyList()),
                    canvasColor = Color.Transparent, externalFacts = facts, playbackKey = playerScreenKey("speed", null),
                    surface = { _, _, _, _, _, _ -> })
            }
        } }
        try {
            repeat(16) { time += 16_666_667L; scene.renderSettlingFrame(time, it, 16) }
            assertTrue(scene.hasText("1.5×"), "the button shows the chosen speed before any report")
            assertTrue(facts.tryEmit(PlayerFact.Properties(1f, 1.0, 1f)))
            repeat(16) { time += 16_666_667L; scene.renderSettlingFrame(time, it, 16) }
            assertTrue(scene.hasText("1.5×"), "the player's first report of 1x does not overwrite the chosen speed")
        } finally { scene.close() }
    }

    private fun ImageComposeScene.hasText(value: String) = semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.any { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } == value
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
