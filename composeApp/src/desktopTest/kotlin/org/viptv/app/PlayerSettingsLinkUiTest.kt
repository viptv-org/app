package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.connection.*
import org.viptv.app.features.player.*
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PlayerSettingsLinkUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val tracks = PlaybackTracks(
        audio = listOf(PlaybackTrack(1, "English · 5.1", true, "en"), PlaybackTrack(2, "Japanese · Stereo", false, "ja")),
        subtitles = listOf(PlaybackTrack(3, "English", true, "en"), PlaybackTrack(4, "English (SDH)", false, "en"), PlaybackTrack(5, "Spanish", false, "es")))

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
    private suspend fun settle(scene: ImageComposeScene, what: String, condition: () -> Boolean) {
        repeat(8) { scene.render(frame++ * 16_666_667L).close() }
        frame = scene.awaitRender(from = frame, what = what, condition = condition)
    }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun label(node: SemanticsNode) = listOf(
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty(),
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty(),
    ).filter { it.isNotBlank() }.joinToString(" ")
    private fun clickable(scene: ImageComposeScene, value: String) = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) }
        .firstOrNull { node -> label(node) == value || flatten(node).any { label(it) == value } }
    private fun click(scene: ImageComposeScene, value: String) {
        frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) { clickable(scene, value) }
    }
    private fun shows(scene: ImageComposeScene, value: String) = nodes(scene).any { label(it) == value }
    private fun capture(scene: ImageComposeScene, name: String) {
        System.getenv("VIPTV_PLAYER_SETTINGS_CAPTURE_DIR")?.let { path ->
            File(path).mkdirs(); scene.render(3_000_000_000L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
        }
    }

    private fun assertLastRow(scene: ImageComposeScene, choices: List<String>) {
        val link = assertNotNull(clickable(scene, PLAYER_SETTINGS_LINK), "The menu has no settings row").boundsInRoot
        for (choice in choices) {
            val row = assertNotNull(clickable(scene, choice), "No \"$choice\" row").boundsInRoot
            assertTrue(link.top >= row.bottom, "The settings row must follow \"$choice\"")
        }
    }

    private fun playerMenu(phone: Boolean, width: Int, height: Int, name: String, open: String) {
        var opened = 0
        val facts = MutableSharedFlow<PlayerFact>(replay = 1)
        facts.tryEmit(PlayerFact.Tracks(tracks))
        val scene = ImageComposeScene(width, height, Density(1f)) { ViptvTheme {
            PlayerScreen(null, true, {}, {}, {}, title = org.viptv.engine.wire.Card(org.viptv.engine.wire.MediaIdentity("m", "movie", emptyList()),
                provider_id = "metadata", title = "Movie", badges = emptyList()), preview = PlayerFact.Progress(842_000, 3_132_000),
                phone = phone, externalFacts = facts, openSettings = { opened++ })
        } }
        try {
            frames(scene); click(scene, open); frames(scene, 20)
            assertTrue(shows(scene, "Audio & subtitles"))
            assertLastRow(scene, listOf("English · 5.1", "Spanish"))
            capture(scene, name)
            click(scene, PLAYER_SETTINGS_LINK)
            assertEquals(1, opened)
        } finally { scene.close() }
    }

    @Test fun thePhoneMenuEndsWithTheSettingsLink() = playerMenu(phone = true, 844, 390, "phone-audio-subtitles-menu", "Audio & subtitles")

    @Test fun theDesktopAndWebMenuEndsWithTheSettingsLink() = playerMenu(phone = false, 1280, 720, "desktop-audio-subtitles-menu", "Audio and subtitles")

    @Test fun theMenuHasNoSettingsRowWithoutAController() {
        val facts = MutableSharedFlow<PlayerFact>(replay = 1)
        facts.tryEmit(PlayerFact.Tracks(tracks))
        val scene = ImageComposeScene(844, 390, Density(1f)) { ViptvTheme {
            PlayerScreen(null, true, {}, {}, {}, phone = true, externalFacts = facts)
        } }
        try {
            frames(scene); click(scene, "Audio & subtitles"); frames(scene, 20)
            assertNull(clickable(scene, PLAYER_SETTINGS_LINK), "Previews without a controller have nowhere to link to")
        } finally { scene.close() }
    }

    @Test fun theTvDrawerEndsWithTheSettingsLinkReachedByDown() = runBlocking {
        var opened = 0
        val lastStyle = "Text colour White"
        var focusManager: FocusManager? = null
        val scene = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(television = true) {
            focusManager = LocalFocusManager.current
            TvPlayerScreen(null, true, {}, {}, {}, null, TvPlaybackExtras(), null, null, null, {}, scene = TvPlayerScene.Tracks,
                initialFacts = listOf(PlayerFact.Tracks(tracks)), openSettings = { opened++ })
        } }
        try {
            settle(scene, "the drawer's settings row") { clickable(scene, PLAYER_SETTINGS_LINK) != null && clickable(scene, lastStyle) != null }
            assertLastRow(scene, listOf("English · 5.1", "Spanish", lastStyle))
            fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
            fun focused() = merged().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
            for (last in listOf("Spanish", lastStyle)) {
                val row = merged().first { label(it) == last && it.config.contains(SemanticsActions.RequestFocus) }
                assertTrue(row.config[SemanticsActions.RequestFocus].action!!.invoke()); settle(scene, "focus on $last") { focused() == last }
                assertEquals(last, focused())
                if (!scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))) requireNotNull(focusManager).moveFocus(FocusDirection.Down)
                scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp)); settle(scene, "focus on the settings row") { focused() == PLAYER_SETTINGS_LINK }
                assertEquals(PLAYER_SETTINGS_LINK, focused(), "Down from \"$last\" must reach the settings row")
            }
            capture(scene, "tv-audio-subtitles-drawer")
            click(scene, PLAYER_SETTINGS_LINK)
            assertEquals(1, opened)
        } finally { scene.close() }
    }

    @Test fun theReattachedRendererReceivesThePriorTrackChoicesAndTheFooterRetakesFocus() {
        val input = PlaybackInput("same", "file:///same.mkv").apply {
            val chosen = PlaybackTracks(listOf(PlaybackTrack(2, "Japanese", true, "ja")),
                listOf(PlaybackTrack(4, "Signs & Songs", true, "en")))
            reportTimingTracks(chosen)
            restoreCurrentTrackChoices()
            viewing.returnToTrackSettings = true
        }
        val requested = mutableListOf<PlayerCommand>()
        val scene = ImageComposeScene(1280, 800, Density(1f)) { ViptvTheme {
            PlayerScreen(input, false, {}, {}, {}, preview = PlayerFact.Progress(50_000, 120_000), openSettings = {},
                surface = { _, _, _, _, observe, commands ->
                    LaunchedEffect(commands) {
                        observe(PlayerFact.Progress(50_000, 120_000))
                        observe(PlayerFact.Tracks(PlaybackTracks(listOf(
                            PlaybackTrack(1, "English", true, "en"), PlaybackTrack(2, "Japanese", false, "ja")),
                            listOf(PlaybackTrack(3, "English", true, "en"), PlaybackTrack(4, "Signs & Songs", false, "en")))))
                        commands.collect { requested += it }
                    }
                })
        } }
        try {
            scene.renderUntil { requested.size >= 2 && clickable(scene, PLAYER_SETTINGS_LINK)?.config?.getOrNull(SemanticsProperties.Focused) == true }
            assertEquals(listOf<PlayerCommand>(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, 2), PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, 4)), requested)
        } finally { scene.close() }
    }

    @Test fun whatWasOpenComesBackWithThePictureOfAFilmThatIsOpenedAgain() {
        fun episode(number: Long) = Card(MediaIdentity("episode-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
            provider_id = "metadata", title = "Episode $number", badges = emptyList(), parent_identity = MediaIdentity("series", "series", emptyList()))
        val panels = mapOf<String, Pair<Viewing.() -> Unit, (ImageComposeScene) -> Boolean>>(
            "tracks" to Pair({ returnToTrackSettings = true }, { clickable(it, PLAYER_SETTINGS_LINK) != null }),
            "timing" to Pair({ returnToTrackSettings = true; returnToSync = SyncKind.Subtitle }, { shows(it, "Subtitle sync") }),
            "episodes" to Pair({ returnToEpisodePicker = true }, { scene -> nodes(scene).any { "Episode 2" in label(it) } }),
        )
        for ((layout, width, height) in listOf(Triple("phone", 844, 390), Triple("desktop", 1280, 720), Triple("tv", 1920, 1080))) {
            for ((panel, checks) in panels) {
                val (opens, open) = checks
                val film = PlaybackInput("again", "https://media.example/index.m3u8").apply { viewing.opens() }
                var input by mutableStateOf<PlaybackInput?>(null)
                var startup by mutableStateOf<StartupProgress?>(startupProgress(null, StartupSignals(opening = true)))
                val scene = ImageComposeScene(width, height, Density(1f)) { ViptvTheme(television = layout == "tv") {
                    PlayerScreen(input, false, {}, {}, {}, title = episode(1), phone = layout == "phone", television = layout == "tv",
                        tvExtras = TvPlaybackExtras(episodes = listOf(episode(1), episode(2))), playEpisode = {}, playbackKey = "film",
                        openSettings = {}, startup = startup, surface = { _, _, _, _, observe, _ ->
                            LaunchedEffect(Unit) { observe(PlayerFact.Progress(50_000, 120_000)); observe(PlayerFact.Tracks(tracks)) }
                        })
                } }
                try {
                    frames(scene)
                    input = film; startup = startupProgress(startup, StartupSignals(buffering = true)); frames(scene)
                    assertFalse(open(scene), "$panel over the opening page on $layout")
                    startup = null
                    scene.renderUntil { open(scene) }
                    frames(scene, 20)
                    assertTrue(open(scene), "$panel on $layout")
                    assertFalse(film.viewing.returnToTrackSettings || film.viewing.returnToEpisodePicker || film.viewing.returnToSync != null)
                } finally { scene.close() }
            }
        }
    }

    private class Visit(width: Int, height: Int, browser: Boolean = false, television: Boolean = false, desktop: Boolean = false) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        })
        val input = PlaybackInput("lease-1", "https://media.example/movie.mp4", positionMillis = 0)
        var systemBack: (() -> Unit)? = null
        val scene = ImageComposeScene(width, height, Density(1f)) {
            val state by controller.state.collectAsState()
            ViptvTheme(television) { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()
                .background(org.viptv.app.theme.Palette.background)) {
                if (state.screen == Screen.Settings) SettingsRoute(state, controller, browser, television, compact = width < 640 && !television,
                    desktop = desktop, entryBackChanged = { systemBack = it })
            } }
        }
        fun open() {
            controller.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "1", localMode = true, playback = input,
                preferences = PreferencesSnapshot(), navBack = listOf(BackEntry(Screen.Home)))
            controller.observePlaybackFor(input, PlayerFact.Progress(842_000, 3_132_000))
            controller.mutable.value = controller.state.value.copy(paused = true, settingsReturnsToPlayer = true, settingsEntrySection = PLAYER_SETTINGS_SECTION, screen = Screen.Settings)
        }
        fun assertBackInThePlayer(route: String) {
            val state = controller.state.value
            assertEquals(Screen.Player, state.screen, "$route did not return to the player")
            assertSame(input, state.playback, route)
            assertTrue(state.paused, "$route must leave the player paused")
            assertEquals(842_000L, input.positionMillis, "$route must return at the same position")
            assertFalse(state.settingsReturnsToPlayer)
        }
        override fun close() { scene.close(); scope.cancel() }
    }

    @Test fun phoneBackFromTheVisitReturnsToThePlayerByEveryRoute() = Visit(390, 844).use { ui ->
        for (route in listOf("in-page arrow", "Android Back", "navigateBack")) {
            ui.open(); frames(ui.scene)
            assertTrue(shows(ui.scene, "Back to player"), "The section shows its way back to the player")
            assertFalse(shows(ui.scene, "Switch profile"), "The visit opens the section, not the Settings list")
            assertEquals(SettingsPage(PLAYER_SETTINGS_SECTION, subpage = false), ui.controller.state.value.settingsPage)
            if (route == "in-page arrow") capture(ui.scene, "phone-subtitles-settings-from-player")
            val systemBack = assertNotNull(ui.systemBack, "Android Back is not routed to the player")
            when (route) {
                "in-page arrow" -> click(ui.scene, "Back to player")
                "Android Back" -> systemBack()
                else -> ui.controller.navigateBack()
            }
            frames(ui.scene)
            ui.assertBackInThePlayer(route)
            assertNull(ui.systemBack, "$route left Android Back routed into Settings")
        }
    }

    @Test fun desktopBackChevronAndEscapeReturnToThePlayer() = runBlocking {
        Visit(1280, 800, desktop = true).use { ui ->
            for (route in listOf("Back chevron", "Escape", "Back to player")) {
                ui.open(); settle(ui.scene, "the way back to the player") { shows(ui.scene, "Back to player") }
                assertTrue(shows(ui.scene, "Back to player"), "Wide layouts show the way back too")
                if (route == "Back chevron") capture(ui.scene, "desktop-subtitles-settings-from-player")
                when (route) {
                    "Back chevron" -> ui.controller.navigateBack()
                    "Escape" -> {
                        assertTrue(ui.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown)), "Escape is not handled")
                        ui.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
                    }
                    else -> click(ui.scene, "Back to player")
                }
                settle(ui.scene, "$route back in the player") { ui.controller.state.value.screen == Screen.Player }
                ui.assertBackInThePlayer(route)
            }
        }
    }

    @Test fun tvRemoteBackFromTheVisitReturnsToThePlayer() = runBlocking {
        Visit(1920, 1080, television = true).use { ui ->
            ui.open(); settle(ui.scene, "the subtitles section") { shows(ui.scene, "Subtitles & audio") }
            assertTrue(shows(ui.scene, "Subtitles & audio"))
            capture(ui.scene, "tv-subtitles-settings-from-player")
            val remoteBack = assertNotNull(ui.systemBack, "TV remote Back is not routed to the player")
            remoteBack(); settle(ui.scene, "the player after remote Back") { ui.controller.state.value.screen == Screen.Player }
            ui.assertBackInThePlayer("TV remote Back")
        }
    }
}
