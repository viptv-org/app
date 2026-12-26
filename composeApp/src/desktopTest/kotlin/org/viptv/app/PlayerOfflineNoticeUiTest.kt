package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerNoticePill
import org.viptv.app.features.player.PlayerNoticeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.PictureInPictureWindow
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackWaitNotice
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseAnotherSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.dismissPlayerNotice
import org.viptv.app.state.nextEpisodePlayable
import org.viptv.app.state.playEpisode
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@RunWith(CaseRunner::class)
class PlayerOfflineNoticeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val series = MediaIdentity("tt-series", "series", emptyList())
    private val show = Card(series, provider_id = "addon:7", title = "Show", badges = emptyList())
    private fun episode(number: Long) = Card(
        MediaIdentity("tt-series:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:7", title = "Episode $number", badges = emptyList(), parent_identity = series)
    private val first = episode(1)
    private val second = episode(2)
    private val third = episode(3)
    private val episodes = listOf(first, second, third)
    private val rows = listOf(SourceCandidate("best", "addon:7", "Best", quality_height = 1080),
        SourceCandidate("other", "addon:7", "Other", quality_height = 720))

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryFiles : DownloadFiles {
        private val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private inner class Shell(downloaded: List<Card> = listOf(first)) : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val network = MutableStateFlow(DownloadNetwork.None)
        private val files = MemoryFiles()
        private val client = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })
        private val engine: DownloadEngine
        val input = PlaybackInput("download:${first.identity.id}", "file:///memory/first", profileId = "p1", durationMillis = 1_800_000)
        val controller: ApplicationController

        init {
            val records = downloaded.map { card ->
                DownloadRecord(id = downloadId("p1", card), profileId = "p1", card = card, seriesTitle = show.title,
                    state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = FakeDownloads.NOW)
            }
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
            engine = DownloadEngine(files, client, network, scope, clock = { FakeDownloads.NOW }, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = ApplicationController(scope, Store(), downloads = engine)
            controller.mutable.value = ApplicationState(
                screen = Screen.Player, selectedProfile = "p1", profiles = listOf(Profile("p1", "Me", null)),
                sourceTitle = first, nextEpisode = second, nextEpisodeStatus = ContinuationStatus.NEXT,
                detail = DetailSnapshot(show, episodes = episodes), playback = input, playingSource = rows.first(), sources = rows,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
                offline = true, offlineCause = OfflineCause.NoNetwork)
        }

        override fun close() {
            controller.job?.cancel()
            scope.cancel()
            client.close()
        }
    }

    private inner class Player(val width: Int, val height: Int, val phone: Boolean, val television: Boolean,
        downloaded: List<Card> = listOf(first), autoplay: Boolean = false, fontScale: Float = 1f) : AutoCloseable {
        val shell = Shell(downloaded)
        private var time = 0L
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        val scene = ImageComposeScene(width, height, Density(1f, fontScale)) {
            ViptvTheme(television = television) {
                val state by shell.controller.state.collectAsState()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(null, true, {}, {}, {}, title = first.copy(title = show.title, subtitle = "S1 E1 · ${first.title}"),
                        phone = phone, television = television, canvasColor = Color.Transparent, externalFacts = facts,
                        tvExtras = TvPlaybackExtras(episodes = episodes, nextEpisode = second), playEpisode = shell.controller::playEpisode,
                        chooseSources = shell.controller::chooseAnotherSource, playbackKey = "current",
                        nextEpisodePlayable = shell.controller.nextEpisodePlayable(second),
                        playerNotice = state.playerNotice, dismissPlayerNotice = shell.controller::dismissPlayerNotice,
                        autoplayNext = autoplay, controlInsets = WindowInsets(0, 0, 0, 0))
                }
            }
        }

        init { frames() }

        fun frames(count: Int = 4) = repeat(count) { time += 16_666_667L; scene.renderSettlingFrame(time, it, count) }
        fun advance(millis: Long) {
            val end = time + millis * 1_000_000L
            var index = 0
            while (time < end) { time += 16_666_667L; scene.renderSettlingFrame(time, index++, 1) }
        }
        fun facts(vararg values: PlayerFact) { values.forEach { assertTrue(facts.tryEmit(it)); frames() } }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun hasText(value: String) = nodes().any { text(it) == value }
        fun texts() = nodes().map(::text)
        private fun label(node: SemanticsNode) = text(node).ifEmpty { node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() }
        private fun placed() = nodes().filter { it.layoutInfo.isPlaced }
        fun bounds(tag: String): Rect? = placed().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot
        fun textBounds(value: String): Rect? = placed().firstOrNull { text(it) == value }?.boundsInRoot
        fun playControls(): List<Rect> = placed().filter { label(it) == "Play" || label(it) == "Pause" }.map { it.boundsInRoot }
        fun click(value: String) {
            try {
                time = maxOf(time, scene.clickWhenReady(what = "a clickable '$value'", from = time / FRAME_NANOS) {
                    nodes().firstOrNull { node -> text(node).contains(value) && node.config.contains(SemanticsActions.OnClick) }
                } * FRAME_NANOS)
            } catch (error: AssertionError) {
                throw AssertionError("${error.message}: loaded ${texts()}", error)
            }
            frames()
        }
        override fun close() { scene.close(); shell.close() }
        fun save(file: File) {
            scene.render(time).use { image -> file.writeBytes(image.encodeToData()!!.bytes) }
        }
    }

    private fun assertPressAnswered(name: String, player: Player) {
        assertEquals(OFFLINE_ACTION_REASON, player.shell.controller.state.value.playerNotice?.text, "$name shows the player notice")
        assertTrue(player.hasText(OFFLINE_ACTION_REASON), "$name shows the player notice in the picture: ${player.texts()}")
        assertSame(player.shell.input, player.shell.controller.state.value.playback, "$name leaves the current playback untouched")
        assertEquals(first, player.shell.controller.state.value.sourceTitle, "$name keeps the same episode")
        assertNull(player.shell.controller.state.value.notice, "$name sets no app notice for later")
    }

    data class Layout(val name: String, val width: Int, val height: Int, val phone: Boolean, val television: Boolean) {
        override fun toString() = name
    }
    private data class Panel(val layout: Layout, val label: String, val keepLabel: String)
    private val layouts = listOf(Layout("phone", 390, 844, true, false), Layout("tablet", 1280, 800, true, false),
        Layout("tv", 1920, 1080, false, true))
    private val pillLayouts = listOf(Layout("phone-portrait", 390, 844, true, false), Layout("phone-landscape", 844, 390, true, false),
        Layout("tv", 1920, 1080, false, true))

    @Test @Each("layouts") fun theNextPressOfflineAnswersInThePlayerOnPhoneTabletAndTv(layout: Layout) {
        Player(layout.width, layout.height, layout.phone, layout.television).use { player ->
            player.click("Next episode")
            assertPressAnswered("${layout.name} Next", player)
            player.advance(4_500)
            assertFalse(player.hasText(OFFLINE_ACTION_REASON), "${layout.name}: the notice leaves after four seconds: ${player.texts()}")
        }
    }

    @Test fun theEpisodeListPressOfflineAnswersInThePlayerOnPhoneTabletAndTv() {
        for (layout in layouts) {
            Player(layout.width, layout.height, layout.phone, layout.television).use { player ->
                player.click("Episodes")
                player.click("S1 E2 Episode 2")
                assertPressAnswered("${layout.name} episode list", player)
                assertEquals(Screen.Player, player.shell.controller.state.value.screen)
            }
        }
    }

    @Test fun theUpNextPanelOfflineOpensWithoutACountdownAndItsPressAnswersInThePlayer() {
        val panels = listOf(Panel(layouts[0], "Next episode", "Watch credits"), Panel(layouts[2], "Play next episode", "Back to details"))
        for ((layout, label, keepLabel) in panels) {
            Player(layout.width, layout.height, layout.phone, layout.television, autoplay = true).use { player ->
                player.facts(PlayerFact.Status("Ended"))
                player.frames(40)
                assertTrue(player.hasText(keepLabel), "${layout.name}: the panel opens: ${player.texts()}")
                assertFalse(player.texts().any { it.startsWith("Next episode in") || it.startsWith("Play next episode in") },
                    "${layout.name}: an unplayable next episode never counts down: ${player.texts()}")
                player.advance(4_500)
                assertNull(player.shell.controller.state.value.sourceTitle?.takeIf { it == second }, "${layout.name}: the countdown never starts it")
                player.click(label)
                assertPressAnswered("${layout.name} up next", player)
                assertTrue(player.hasText(keepLabel), "${layout.name}: the panel stays for another choice: ${player.texts()}")
            }
        }
    }

    @Test fun theUpNextCountdownStillRunsToADownloadedNextEpisodeOffline() = runBlocking<Unit> {
        Player(390, 844, phone = true, television = false, downloaded = listOf(first, second), autoplay = true).use { player ->
            player.facts(PlayerFact.Status("Ended"))
            player.frames(40)
            assertTrue(player.texts().any { it.startsWith("Next episode in") }, "a downloaded next episode still counts down: ${player.texts()}")
            player.advance(3_500)
            awaitState(what = "the downloaded next episode plays") { player.shell.controller.state.value.sourceTitle == second }
            assertNull(player.shell.controller.state.value.playerNotice)
            assertEquals(second, player.shell.controller.state.value.sourceTitle)
        }
    }

    @Test fun pictureInPictureNextOfflineAnswersInThePlayer() {
        Player(390, 844, phone = true, television = false).use { player ->
            val offer = assertNotNull(PictureInPictureWindow.next.value, "a known next episode offers the window action")
            offer()
            player.frames()
            assertPressAnswered("picture in picture Next", player)
        }
    }

    @Test fun theStreamsPressOfflineAnswersInThePlayerOnTv() {
        Player(1920, 1080, phone = false, television = true).use { player ->
            player.click("Source")
            assertPressAnswered("TV Source", player)
            assertFalse(player.shell.controller.state.value.playerSources, "the picker that needs the server never opens")
        }
    }

    @Test fun noNoticeSetInThePlayerAppearsAfterLeavingIt() {
        val shell = Shell()
        try {
            shell.controller.mutable.value = shell.controller.state.value.copy(playback = null, playerReturn = Screen.Home)
            val scene = ImageComposeScene(390, 844, Density(1f)) {
                ViptvTheme { App(providedController = shell.controller, manageControllerLifecycle = false) }
            }
            try {
                var frame = 0L
                fun render(count: Int = 20) = repeat(count) { scene.render(frame++ * FRAME_NANOS).close() }
                render()
                val nodes = { scene.semanticsOwners.flatMap { owner -> flatten(owner.rootSemanticsNode) } }
                val click = scene.clickWhenReady(what = "the player's Next episode button") { nodes().firstOrNull {
                    node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Next episode" } == true &&
                        node.config.contains(SemanticsActions.OnClick) } }
                render(maxOf(20, click.toInt()))
                val inPlayer = nodes().map { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }
                assertTrue(OFFLINE_ACTION_REASON in inPlayer, "the press answers inside the player: $inPlayer")
                shell.controller.closePlayer()
                render(30)
                val shown = nodes().map { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }
                assertTrue(nodes().none { it.config.getOrNull(SemanticsProperties.TestTag) == "notice-toast" }, "no toast follows the player: $shown")
                assertFalse(OFFLINE_ACTION_REASON in shown, "no offline notice is left for later: $shown")
                assertNull(shell.controller.state.value.notice)
                assertNull(shell.controller.state.value.playerNotice)
            } finally { scene.close() }
        } finally { shell.close() }
    }

    @Test fun thePlayerNoticePillFitsAtEveryTextSizeWithoutCoveringTheTransport() {
        for (layout in pillLayouts) for (fontScale in listOf(1f, 1.3f, 2f)) {
            Player(layout.width, layout.height, layout.phone, layout.television, fontScale = fontScale).use { player ->
                player.click("Next episode")
                player.frames(10)
                val name = "${layout.name} at text $fontScale"
                val pill = assertNotNull(player.bounds(PlayerNoticeTag), "$name: no pill: ${player.texts()}")
                val label = assertNotNull(player.textBounds(OFFLINE_ACTION_REASON), "$name: no notice text: ${player.texts()}")
                assertTrue(pill.left >= -0.5f && pill.top >= -0.5f && pill.right <= layout.width + 0.5f && pill.bottom <= layout.height + 0.5f,
                    "$name: the pill leaves the player: $pill")
                assertTrue(label.left >= pill.left - 0.5f && label.right <= pill.right + 0.5f && label.top >= pill.top - 0.5f && label.bottom <= pill.bottom + 0.5f,
                    "$name: the text is cut: text $label pill $pill")
                val minHeight = if (layout.television) 64f else 40f
                assertTrue(pill.height >= minHeight - 0.5f, "$name: the pill is shorter than its minimum height: ${pill.height}")
                assertTrue(pill.height >= label.height, "$name: the text is cut: text ${label.height} pill ${pill.height}")
                val maxTextWidth = if (layout.television) 1036f else 326f
                assertTrue(label.width < maxTextWidth, "$name: the notice wraps or ellipsizes: text width ${label.width}")
                for (control in player.playControls()) assertFalse(pill.overlaps(control),
                    "$name: the pill covers a transport control: pill $pill control $control")
            }
        }
    }

    @Test fun capturesThePlayerNoticeBeforeAndAfter() {
        val dir = System.getenv("VIPTV_PLAYER_OFFLINE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for (layout in pillLayouts) for (fontScale in listOf(1f, 1.3f, 2f)) {
            Player(layout.width, layout.height, layout.phone, layout.television, fontScale = fontScale).use { player ->
                val name = "${layout.name}-text-${if (fontScale == 1f) "1.0" else fontScale.toString()}"
                player.frames(30)
                player.save(File(dir, "before-$name.png"))
                player.click("Next episode")
                player.frames(30)
                player.save(File(dir, "after-$name.png"))
            }
        }
    }

    private data class NoticeDraw(val pill: Rect, val label: Rect, val lines: Int, val truncated: Boolean, val detail: String = "")

    private fun noticeDraw(layout: Layout, text: String, fontScale: Float): NoticeDraw {
        val scene = ImageComposeScene(layout.width, layout.height, Density(1f, fontScale)) {
            ViptvTheme(television = layout.television) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerNoticePill(text, television = layout.television, phone = layout.phone, topInset = 0.dp, scale = 1f)
                }
            }
        }
        try {
            repeat(4) { scene.render(it * FRAME_NANOS).close() }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.filter { it.layoutInfo.isPlaced }
            val pill = assertNotNull(nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerNoticeTag }, "no pill for $text").boundsInRoot
            val node = assertNotNull(nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { span -> span.text == text } == true }, "no text for $text")
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val result = layouts.first()
            val truncated = result.didOverflowHeight || result.isLineEllipsized(result.lineCount - 1)
            return NoticeDraw(pill, node.boundsInRoot, result.lineCount, truncated,
                "size=${result.size} overflowW=${result.didOverflowWidth} overflowH=${result.didOverflowHeight} constraints=${result.layoutInput.constraints}")
        } finally { scene.close() }
    }

    @Test fun aLongWaitIsSaidInFullInEveryLayoutUntilThePictureStops() {
        for (layout in pillLayouts + Layout("desktop", 1440, 900, false, false)) for (notice in PlaybackWaitNotice.entries) {
            for (fontScale in listOf(1f, 1.3f, 2f)) assertFalse(noticeDraw(layout, notice.text, fontScale).truncated, "${layout.name} cuts \"${notice.text}\" at text $fontScale")
            var paused by mutableStateOf(false)
            var failure by mutableStateOf<PlaybackFailure?>(null)
            val input = PlaybackInput("waiting", "https://media.example/film", durationMillis = 1_800_000)
            val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
                ViptvTheme(television = layout.television) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        PlayerScreen(input, paused, {}, {}, {}, title = show, phone = layout.phone, television = layout.television, canvasColor = Color.Transparent,
                            surface = { _, _, _, _, _, _ -> }, waitNotice = notice.text, failure = failure, controlInsets = WindowInsets(0, 0, 0, 0))
                    }
                }
            }
            var time = 0L
            fun shown(): Boolean {
                repeat(4) { scene.render(time).close(); time += FRAME_NANOS }
                return scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.any { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerNoticeTag }
            }
            try {
                assertTrue(shown(), "${layout.name}: ${notice.text}")
                paused = true
                assertFalse(shown(), "${layout.name}: a paused player waits for the viewer")
                paused = false; failure = PlaybackFailure.DeviceStalled
                assertFalse(shown(), "${layout.name}: the failure page says it now")
            } finally { scene.close() }
        }
    }

    @Test fun aLongerPlayerNoticeWrapsToFourLinesAndEllipsizesAfterThat() {
        val long = "This is a much longer player notice that has to wrap onto more lines than the pill can show here, so it keeps going and going. ".repeat(6)
        for (layout in pillLayouts) for (fontScale in listOf(1f, 2f)) {
            val short = noticeDraw(layout, OFFLINE_ACTION_REASON, fontScale)
            val wrapped = noticeDraw(layout, long, fontScale)
            val name = "${layout.name} at text $fontScale"
            assertTrue(short.lines == 1 && !short.truncated, "$name: the connection notice stays on one line, saw ${short.lines} lines, truncated ${short.truncated}, pill ${short.pill}, label ${short.label}, ${short.detail}")
            assertTrue(wrapped.lines == 4 && wrapped.truncated, "$name: the long notice wraps to four lines and ellipsizes, saw ${wrapped.lines} lines, truncated ${wrapped.truncated}, ${wrapped.detail}")
            assertTrue(wrapped.pill.height >= wrapped.label.height, "$name: the wrapped text is cut: text ${wrapped.label.height} pill ${wrapped.pill.height}")
            assertTrue(wrapped.label.left >= wrapped.pill.left - 0.5f && wrapped.label.right <= wrapped.pill.right + 0.5f &&
                wrapped.label.top >= wrapped.pill.top - 0.5f && wrapped.label.bottom <= wrapped.pill.bottom + 0.5f,
                "$name: the wrapped text leaves the pill: text ${wrapped.label} pill ${wrapped.pill}")
            assertTrue(wrapped.pill.height > short.pill.height, "$name: the wrapped pill grew: ${wrapped.pill} vs ${short.pill}")
        }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
