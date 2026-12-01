package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.player.LocalSubtitleClearance
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.SubtitleClearance
import org.viptv.app.player.subtitleObstacle
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class SubtitleClearanceUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun episode() = Card(MediaIdentity("private-1", "series", emptyList(), EpisodeCoordinates("aired", 1, 14)),
        metadata = CardMetadata(runtime_minutes = 24), provider_id = "addon:7", title = "Episode 14", badges = emptyList())

    @Test fun theTvControlsRaiseTheSubtitleAreaAboveThePills() {
        val clearance = SubtitleClearance()
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        val scene = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(television = true) {
            CompositionLocalProvider(LocalSubtitleClearance provides clearance) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvPlayerScreen(null, true, {}, {}, {}, episode(), TvPlaybackExtras(episodes = listOf(episode())),
                        null, null, null, { }, scene = TvPlayerScene.Controls, externalFacts = facts, playbackKey = "current")
                }
            }
        } }
        try {
            facts.tryEmit(PlayerFact.Progress(9_000, 1_420_000)); facts.tryEmit(PlayerFact.Status("Playing"))
            scene.renderUntil(what = "the TV controls report their top") { clearance.top != null }
            val top = assertNotNull(clearance.top)
            assertTrue(top in 780f..870f, "the pill row's top edge, above the timeline: $top")
        } finally { scene.close() }
    }

    @Test fun thePhoneChromeRaisesTheSubtitleArea() {
        val clearance = SubtitleClearance()
        val scene = ImageComposeScene(844, 390, Density(1f)) { ViptvTheme(false) {
            CompositionLocalProvider(LocalSubtitleClearance provides clearance) {
                PlayerScreen(null, true, {}, {}, {}, phone = true, preview = PlayerFact.Progress(60_000, 1_420_000), playbackKey = "current")
            }
        } }
        try {
            scene.renderUntil(what = "the phone chrome reports its top") { clearance.top != null }
            val top = assertNotNull(clearance.top)
            assertTrue(top in 200f..380f, "the bottom chrome's top edge: $top")
        } finally { scene.close() }
    }

    @Test fun aHiddenObstacleReleasesTheSubtitleArea() {
        val clearance = SubtitleClearance()
        var lower by mutableStateOf(true)
        val scene = ImageComposeScene(400, 400, Density(1f)) {
            CompositionLocalProvider(LocalSubtitleClearance provides clearance) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.offset(y = 300.dp).fillMaxWidth().height(40.dp).subtitleObstacle())
                    if (lower) Box(Modifier.offset(y = 250.dp).fillMaxWidth().height(40.dp).subtitleObstacle())
                }
            }
        }
        try {
            scene.renderUntil(what = "both obstacles report") { clearance.top == 250f }
            lower = false
            scene.renderUntil(what = "the removed obstacle stops counting") { clearance.top == 300f }
        } finally { scene.close() }
    }
}
