package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.viptv.app.FakeDownloads.Companion.GIB
import org.viptv.app.FakeDownloads.Companion.NOW
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.components.LocalSelectPresentation
import org.viptv.app.components.PhoneBottomBar
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.SelectPresentation
import org.viptv.app.components.bottomBarSlide
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.downloads.DownloadActions
import org.viptv.app.features.downloads.DownloadsScreen
import org.viptv.app.features.downloads.LocalDownloadActions
import org.viptv.app.features.downloads.LocalDownloadIndex
import org.viptv.app.features.downloads.ReleaseFollowUpSheet
import org.viptv.app.features.downloads.SeriesDownloadPlan
import org.viptv.app.features.downloads.rememberDownloadIndex
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.disconnect
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PhoneSheetNavBarTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val profile = Profile("p1", "Parent", null)
    private val card = episode(1, 3)
    private val source = SourceCandidate("s1", "addon:torrentio", "Torrentio 1080p", quality_height = 1080,
        presentation = SourcePresentation(provider_name = "Torrentio", size_bytes = 2 * GIB))

    private class Files : DownloadFiles {
        private val stored = Collections.synchronizedMap(mutableMapOf<String, ByteArray>())
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/downloads/$name"
        override fun freeBytes() = 100L * GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private inner class Shell(record: DownloadRecord) : AutoCloseable {
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val client = HttpClient(MockEngine {
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        private val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        private val files = Files()
        val engine: DownloadEngine
        val controller: ApplicationController
        val scene: ImageComposeScene
        private var frame = 0L

        init {
            files.write(record.fileName, ByteArray(record.bytesDone.toInt()))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
            engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), scope, clock = { NOW },
                retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
            controller = ApplicationController(scope, store, downloads = engine)
            controller.connection = remote
            controller.mutable.value = ApplicationState(screen = Screen.Downloads, profiles = listOf(profile),
                selectedProfile = profile.id, downloads = engine.items.value)
            scene = ImageComposeScene(390, 844, Density(1f)) {
                App(providedController = controller, manageControllerLifecycle = false)
            }
        }

        fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun texts() = nodes().map(::text).filter(String::isNotBlank)
        fun node(label: String) = nodes().firstOrNull {
            text(it) == label && (it.config.contains(SemanticsActions.OnClick) || label == it.config.getOrNull(SemanticsProperties.PaneTitle))
        } ?: nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == label }
            ?: fail("no '$label' in ${texts()}")
        fun click(label: String) = assertTrue(assertNotNull(nodes().firstOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) },
            "no clickable $label: ${texts()}").config[SemanticsActions.OnClick].action!!.invoke(), "$label is clickable")
        fun tap(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            frames(30)
        }
        fun tapNode(node: SemanticsNode) = tap(node.boundsInRoot.center)
        fun sheetShown(title: String) = nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == title }

        override fun close() {
            scene.close()
            controller.disconnect()
            scope.cancel()
            remote.close()
        }
    }

    private fun record() = DownloadRecord(downloadId(profile.id, card), profile.id, card, seriesTitle = "Severance",
        state = DownloadState.Completed, bytesDone = 2_000_000, bytesTotal = 2_000_000, addedAtMillis = NOW - 3_600_000L,
        source = source, pinned = true)

    @Test fun aTapOnTheBottomBarWhileDownloadDetailsIsOpenOnlyClosesTheSheet() {
        Shell(record()).use { shell ->
            shell.frames()
            assertEquals(Screen.Downloads, shell.controller.state.value.screen)
            shell.tapNode(shell.nodes().first { shell.text(it).contains("S1 E3") && it.config.contains(SemanticsActions.OnClick) })
            shell.frames(40)
            assertTrue(shell.sheetShown("Download details"), "the row opens the details sheet: ${shell.texts()}")

            shell.tapNode(shell.node("My List"))
            assertEquals(Screen.Downloads, shell.controller.state.value.screen, "the bar behind the sheet does not navigate")
            assertTrue(shell.sheetShown("Download details"), "the sheet covers the bar so its tap hits the sheet, not the bar")

            shell.tap(Offset(195f, 60f))
            assertFalse(shell.sheetShown("Download details"), "a tap outside the sheet only closes the sheet")
            shell.tapNode(shell.node("My List"))
            shell.frames(30)
            assertEquals(Screen.Library, shell.controller.state.value.screen, "the bar works again once the sheet is gone")
        }
    }

    @Test fun aTapOnTheBottomBarWhileTheReleasePromptIsOpenOnlyClosesIt() {
        val fake = FakeDownloads()
        val actions = fake.actions()
        val series = Card(MediaIdentity("tt-series", "series", emptyList()), provider_id = "addon:cinemeta", title = "Severance", badges = emptyList())
        val episodes = listOf(episode(1, 1, progress = 1.0), episode(1, 2), episode(1, 3))
        actions.chooseSeriesSource(series, episodes[1], SeriesDownloadPlan(episodes, emptyMap(), NOW))
        actions.sourcePicked(source)
        val navigated = mutableListOf<Screen>()
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                CompositionLocalProvider(LocalDownloadActions provides actions, LocalDownloadIndex provides rememberDownloadIndex(actions)) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        Box(Modifier.fillMaxSize().background(Palette.background))
                        Box(Modifier.align(Alignment.BottomCenter)) { PhoneBottomBar(Screen.Downloads, { navigated += it }, bottomBarSlide(hidden = false)) }
                        actions.releasePrompt?.let { ReleaseFollowUpSheet(it, actions) }
                    }
                }
            }
        }
        try {
            repeat(40) { scene.render(it * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            val title = nodes.any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Download more from this release?" }
            assertTrue(title, "the release prompt is open")
            val tab = nodes.first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "My List"
            }
            val at = tab.boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            repeat(30) { scene.render(it * 16_666_667L).close() }
            assertTrue(navigated.isEmpty(), "the bar behind the prompt does not navigate: $navigated")
            if (actions.releasePrompt != null) {
                val scrim = Offset(195f, 60f)
                scene.sendPointerEvent(PointerEventType.Press, scrim)
                scene.sendPointerEvent(PointerEventType.Release, scrim)
                repeat(30) { scene.render(30 * 16_666_667L + it * 16_666_667L).close() }
            }
            assertEquals(null, actions.releasePrompt, "the prompt is dismissed, either by the scrim or by the sheet row under the tap")
            val tabAgain = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "My List"
            }
            val atAgain = tabAgain.boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, atAgain)
            scene.sendPointerEvent(PointerEventType.Release, atAgain)
            repeat(10) { scene.render(60 * 16_666_667L + it * 16_666_667L).close() }
            assertEquals(listOf(Screen.Library), navigated, "the bar works again once the prompt is gone")
        } finally { scene.close() }
    }

    @Test fun aTapOnTheBottomBarWhileAFilterChipSheetIsOpenOnlyClosesIt() {
        val navigated = mutableListOf<Screen>()
        val options = listOf(SelectOption("en", "English"), SelectOption("es", "Spanish"), SelectOption("fr", "French"))
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                CompositionLocalProvider(LocalSelectPresentation provides SelectPresentation.Sheet) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        val expanded = remember { mutableStateOf(true) }
                        Box(Modifier.fillMaxSize()) { SearchableSelect("Audio language", options, emptyList(), {}, open = expanded) }
                        Box(Modifier.align(Alignment.BottomCenter)) { PhoneBottomBar(Screen.Downloads, { navigated += it }, bottomBarSlide(hidden = false)) }
                    }
                }
            }
        }
        try {
            repeat(40) { scene.render(it * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio language" }, "the filter sheet is open")
            val tab = nodes.first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "My List"
            }
            val at = tab.boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            repeat(30) { scene.render(30 * 16_666_667L + it * 16_666_667L).close() }
            assertTrue(navigated.isEmpty(), "the bar behind the filter sheet does not navigate: $navigated")
            var after = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            if (after.any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio language" }) {
                val scrim = Offset(195f, 40f)
                scene.sendPointerEvent(PointerEventType.Press, scrim)
                scene.sendPointerEvent(PointerEventType.Release, scrim)
                repeat(30) { scene.render(60 * 16_666_667L + it * 16_666_667L).close() }
                after = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            }
            assertFalse(after.any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio language" }, "the filter sheet closes")
            val tabAgain = after.first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "My List"
            }
            val atAgain = tabAgain.boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, atAgain)
            scene.sendPointerEvent(PointerEventType.Release, atAgain)
            repeat(10) { scene.render(90 * 16_666_667L + it * 16_666_667L).close() }
            assertEquals(listOf(Screen.Library), navigated, "the bar works again once the filter sheet is gone")
        } finally { scene.close() }
    }

    @Test fun aTapOnTheBottomBarWhileTheStorageLimitDialogIsOpenOnlyClosesIt() {
        val waiting = FakeDownloads.item(card, DownloadState.WaitingForSpace, done = GIB)
        val fake = FakeDownloads(listOf(waiting))
        val actions = fake.actions()
        val navigated = mutableListOf<Screen>()
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme {
                CompositionLocalProvider(LocalDownloadActions provides actions, LocalDownloadIndex provides rememberDownloadIndex(actions)) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        DownloadsScreen(actions, offline = false, browse = {}, showTitle = false)
                        Box(Modifier.align(Alignment.BottomCenter)) { PhoneBottomBar(Screen.Downloads, { navigated += it }, bottomBarSlide(hidden = false)) }
                    }
                }
            }
        }
        try {
            repeat(20) { scene.render(it * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            val raise = nodes.first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "Raise limit"
            }
            assertTrue(raise.config[SemanticsActions.OnClick].action!!.invoke())
            repeat(20) { scene.render(it * 16_666_667L).close() }
            val dialog = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            assertTrue(dialog.any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "Storage limit" },
                "the storage limit dialog is open")
            val tab = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == "My List"
            }
            val at = tab.boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            repeat(30) { scene.render(it * 16_666_667L).close() }
            assertTrue(navigated.isEmpty(), "the bar behind the dialog does not navigate: $navigated")
        } finally { scene.close() }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
