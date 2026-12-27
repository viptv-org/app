package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.DESKTOP_PLAYBACK_UNAVAILABLE
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerRoute
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(CaseRunner::class)
class PlayerFailureOwnershipUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("full-dive", "episode", emptyList(), EpisodeCoordinates("aired", 1, 4)), provider_id = "addon:7",
        title = "Episode 4", badges = emptyList())
    private val source = SourceCandidate("opaque-stream", "addon:1", "Torrentio TB 1080p")
    private val headline = "This source stopped working"

    @Test @Each("layouts") fun aGlobalErrorDuringPlaybackNeverDrawsTheFailurePage(layout: Layout) {
        ControllerClock().use { clock ->
            val controller = ApplicationController(clock.scope, store, playbackPlatform = layout.platform)
            controller.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "profile", sourceTitle = title,
                sources = listOf(source), playingSource = source, preferences = PreferencesSnapshot(),
                presentation = PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted),
                error = "Could not load the next episode.")
            val scene = uiScene(layout.width, layout.height) { ViptvTheme(television = layout.television) {
                val state by controller.state.collectAsState()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerRoute(state, controller, layout.television, layout.phone, browser = false, backChanged = {})
                }
            } }
            try {
                val frame = scene.renderUntil(clock, what = { "the $layout player title" }) { title.title in texts(scene) }
                assertFalse(headline in texts(scene) || DESKTOP_PLAYBACK_UNAVAILABLE in texts(scene),
                    "$layout: an unrelated error leaves the player alone; saw ${texts(scene)}")
                clock.act { controller.updateState { it.copy(playbackFailure = PlaybackFailure.Failed) } }
                scene.renderUntil(clock, from = frame, what = { "the $layout failure page" }) { headline in texts(scene) }
                assertTrue(texts(scene).any { "Torrentio" in it }, "$layout: the page names the playing source; saw ${texts(scene)}")
            } finally { scene.close() }
        }
    }

    @Test @Each("shown") fun aDesktopSourceThatPlayedStoppedWorkingInsteadOfNeverFittingThisDevice(shown: Boolean) {
        ControllerClock().use { clock ->
            val controller = ApplicationController(clock.scope, store, playbackPlatform = ClientPlatform.DesktopLinux)
            controller.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "profile", sourceTitle = title,
                sources = listOf(source), playingSource = source, preferences = PreferencesSnapshot(), playbackFailure = PlaybackFailure.Failed,
                presentation = PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted).takeIf { shown })
            val scene = uiScene(1280, 800) { ViptvTheme(television = false) {
                val state by controller.state.collectAsState()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerRoute(state, controller, television = false, phone = false, browser = false, backChanged = {})
                }
            } }
            try {
                scene.renderUntil(clock, what = { "the desktop failure page" }) { "Try again" in texts(scene) }
                assertEquals(shown, headline in texts(scene), "${texts(scene)}")
                assertEquals(!shown, DESKTOP_PLAYBACK_UNAVAILABLE in texts(scene), "${texts(scene)}")
            } finally { scene.close() }
        }
    }
    private val shown = listOf(true, false)

    enum class Layout(val width: Int, val height: Int, val platform: ClientPlatform, val phone: Boolean, val television: Boolean) {
        Phone(844, 390, ClientPlatform.AndroidPhone, phone = true, television = false),
        Television(1920, 1080, ClientPlatform.AndroidTv, phone = false, television = true),
    }
    private val layouts = Layout.entries

    private fun texts(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.map(::text)
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
