@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.live.surfChannel
import org.viptv.app.features.player.CancelHint
import org.viptv.app.features.player.PlayerRoute
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.features.player.liveReconnectingLabel
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

class LiveRecoveryUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val bbc = surfChannel(101, "BBC News", group = "News")
    private val startup = StartupProgress(StartupStage.Opening, 0.33f, "Opening Live HD…")

    @Test fun reconnectingLabelFormatsChannelNameAndBlankFallback() {
        assertEquals("Reconnecting to BBC News…", liveReconnectingLabel("BBC News"))
        assertEquals("Reconnecting to BBC News…", liveReconnectingLabel("  BBC News  "))
        assertEquals("Reconnecting…", liveReconnectingLabel(null))
        assertEquals("Reconnecting…", liveReconnectingLabel("   "))
    }

    @Test fun phoneDesktopAndTvShowReconnectingLabelDuringLiveRecovery() {
        val layouts = listOf(
            Triple("phone", 844 to 390, true to false),
            Triple("desktop", 1440 to 900, false to false),
            Triple("television", 1920 to 1080, false to true),
        )
        for ((name, size, flags) in layouts) {
            val (phone, tv) = flags
            val scene = ImageComposeScene(size.first, size.second, Density(1f)) {
                ViptvTheme(television = tv) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        if (tv) {
                            TvPlayerScreen(
                                input = null, paused = false, toggle = {}, observe = {}, close = {},
                                title = bbc.channel.card, extras = TvPlaybackExtras(),
                                chooseSources = {}, playEpisode = null, retry = {}, backChanged = {},
                                initialFacts = listOf(PlayerFact.Presentation(PresentationProof.NativeRendererPresented)),
                                liveReconnecting = true,
                            )
                        } else {
                            PlayerScreen(
                                input = null, paused = false, toggle = {}, observe = {}, close = {},
                                title = bbc.channel.card, phone = phone,
                                liveChannel = bbc, liveReconnecting = true,
                            )
                        }
                    }
                }
            }
            try {
                frames(scene)
                val shown = texts(scene)
                assertTrue("Reconnecting to BBC News…" in shown, "$name must show reconnecting label; saw $shown")
            } finally { scene.close() }
        }
    }

    @Test fun firstOpenRecoveryReplacesStartupOpeningCopyWithReconnecting() {
        for (tv in listOf(false, true)) {
            val scene = ImageComposeScene(if (tv) 1920 else 1280, if (tv) 1080 else 720, Density(1f)) {
                ViptvTheme(television = tv) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        if (tv) {
                            TvPlayerScreen(
                                input = null, paused = false, toggle = {}, observe = {}, close = {},
                                title = bbc.channel.card, extras = TvPlaybackExtras(),
                                chooseSources = {}, playEpisode = null, retry = {}, backChanged = {},
                                startup = startup, liveReconnecting = true,
                            )
                        } else {
                            PlayerScreen(
                                input = null, paused = false, toggle = {}, observe = {}, close = {},
                                title = bbc.channel.card, startup = startup, liveChannel = bbc,
                                liveReconnecting = true,
                            )
                        }
                    }
                }
            }
            try {
                frames(scene)
                val shown = texts(scene)
                assertTrue("Reconnecting to BBC News…" in shown, "tv=$tv shows reconnecting; saw $shown")
                assertFalse("Opening Live HD…" in shown, "tv=$tv replaces opening copy; saw $shown")
                if (tv) assertTrue(CancelHint in shown, "tv first-open reconnecting shows cancel hint; saw $shown")
            } finally { scene.close() }
        }
    }

    @Test fun blankChannelTitleFallsBackToGenericReconnecting() {
        val unnamed = bbc.channel.card.copy(title = "   ")
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(television = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(
                        input = null, paused = false, toggle = {}, observe = {}, close = {},
                        title = unnamed, liveReconnecting = true,
                    )
                }
            }
        }
        try {
            frames(scene)
            assertTrue("Reconnecting…" in texts(scene), texts(scene).toString())
        } finally { scene.close() }
    }

    @Test fun tvBackDuringReconnectingClosesPlayerInsteadOfOpeningGuide() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = ApplicationController(scope, store)
        val page = LivePage(channels = listOf(bbc.channel), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE)
        controller.mutable.value = ApplicationState(
            screen = Screen.Player,
            playerReturn = Screen.Live,
            selectedProfile = "profile",
            livePage = page,
            sourceTitle = bbc.channel.card,
            sources = listOf(SourceCandidate("live-1", "xtream:1", "BBC News")),
            playingSource = SourceCandidate("live-1", "xtream:1", "BBC News"),
            liveReconnecting = true,
            preferences = PreferencesSnapshot(),
        ).answering(Screen.Live)
        controller.startLiveSurf(bbc.id)
        var backHandler: (() -> Unit)? = null
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                val state by controller.state.collectAsState()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerRoute(state, controller, television = true, phone = false, browser = false, backChanged = { backHandler = it })
                }
            }
        }
        try {
            scene.renderUntil(what = "reconnecting label") { "Reconnecting to BBC News…" in texts(scene) }
            assertNotNull(backHandler).invoke()
            scene.renderUntil(what = "player closed") { controller.state.value.screen == Screen.Live }
            assertFalse(controller.state.value.liveReconnecting)
            assertNull(controller.liveRecovery)
        } finally {
            controller.closePlayer()
            scene.close()
            scope.cancel()
        }
    }

    @Test fun backControlCancelsPhoneFirstOpenReconnecting() {
        var closed = 0
        val scene = ImageComposeScene(844, 390, Density(1f)) {
            ViptvTheme(television = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(
                        input = null, paused = false, toggle = {}, observe = {}, close = { closed++ },
                        title = bbc.channel.card, phone = true, startup = startup, liveChannel = bbc,
                        liveReconnecting = true,
                    )
                }
            }
        }
        try {
            frames(scene)
            assertTrue("Reconnecting to BBC News…" in texts(scene))
            val back = nodes(scene).single { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == "Back" }
            }
            assertTrue(back.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, closed)
        } finally { scene.close() }
    }

    private fun frames(scene: ImageComposeScene, count: Int = 16) {
        repeat(count) { scene.render(it * 16_666_667L).close() }
    }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun texts(scene: ImageComposeScene) = nodes(scene).flatMap {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text }
    }
}
