package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.*
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.updates.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(CaseRunner::class)
class UpdateWaitsForTheViewerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @AfterTest fun close() { scope.cancel() }

    private val asks: Map<String, @Composable (dismiss: () -> Unit) -> Unit> = mapOf(
        "alert dialog" to { dismiss -> InputAlertDialog(onDismissRequest = dismiss, confirmButton = {}, text = { Text(OPEN) }) },
        "dialog" to { dismiss -> InputDialog(dismiss) { Text(OPEN) } },
        "popup" to { dismiss -> InputPopup(dismiss) { Text(OPEN) } },
        "sheet" to { dismiss -> PhoneSheet(visible = true, title = "Sheet", dismiss = dismiss, touch = true) { Text(OPEN) } },
        "cover" to { _ -> Box(Modifier.fillMaxSize()) { CoversScreen(); Text(OPEN) } },
        "menu" to { dismiss -> Box { InputMenu(expanded = true, onDismissRequest = dismiss) { Text(OPEN) } } })

    private inner class Stage(width: Int, height: Int, private val television: Boolean = false) : AutoCloseable {
        val platform = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }
        val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/update.json") }
        val field = FocusRequester()
        val elsewhere = FocusRequester()
        var ask by mutableStateOf<(@Composable (dismiss: () -> Unit) -> Unit)?>(null)
        private var typed by mutableStateOf("")
        private var frame = 0L
        private val scene = uiScene(width, height) {
            AppWithUpdates(updater, television, promptAllowed = true) {
                ViptvTheme(television) {
                    Column(Modifier.fillMaxSize().background(Palette.background)) {
                        AppTextField(typed, { typed = it }, Modifier.focusRequester(field), label = "Name")
                        TextButton({}, Modifier.focusRequester(elsewhere)) { Text("Elsewhere") }
                    }
                    ask?.invoke { ask = null }
                }
            }
        }
        fun frames(count: Int = 40) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
        fun shows(text: String) = nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } ||
            node.config.getOrNull(SemanticsProperties.EditableText)?.text == text }
        fun press(label: String) {
            val node = nodes().first { it.config.contains(SemanticsActions.OnClick) && it.children.any { child ->
                child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } } }
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
        }
        fun type(text: String) {
            field.requestFocus(); frames()
            nodes().first { it.config.contains(SemanticsActions.SetText) }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
            frames()
        }
        fun startDownload() { frames(); updater.foreground(playing = false); updater.accept(); frames() }
        fun finishDownload() { platform.downloadGate!!.complete(Unit); frames() }
        fun waitsWith(name: String, kept: String) {
            assertEquals(emptyList(), platform.installs, "$name: nothing installs")
            assertIs<UpdateStatus.Ready>(updater.state.value.status, name)
            assertTrue(shows("Update ready"), "$name: the card says so")
            assertTrue(shows(kept), "$name: it stays")
        }
        override fun close() = scene.close()
    }

    private val windows = listOf(390 to 844, 1280 to 800, 1440 to 900)

    @Test fun aFinishedDownloadLeavesAnOpenDialogAloneAndWaitsForInstall() {
        for ((width, height) in windows) for ((name, ask) in asks) Stage(width, height).use { stage ->
            stage.startDownload()
            stage.ask = ask; stage.frames()
            stage.finishDownload()
            stage.waitsWith("$name at $width", OPEN)
            stage.ask = null; stage.frames()
            assertEquals(emptyList(), stage.platform.installs, "$name: closing it installs nothing")
            stage.press("Install")
            assertEquals(1, stage.platform.installs.size, "$name: Install does")
            assertTrue(stage.shows("Updating VIPTV to 0.1.1301…"))
        }
    }

    @Test fun aFinishedDownloadLeavesTheTextBeingTypedAlone() {
        for ((width, height) in windows) Stage(width, height).use { stage ->
            stage.startDownload()
            stage.type("Livi")
            stage.finishDownload()
            stage.waitsWith("a field at $width", "Livi")
            stage.elsewhere.requestFocus(); stage.frames()
            assertEquals(emptyList(), stage.platform.installs, "leaving the field installs nothing")
        }
    }

    data class Use(val control: String, val layout: String) {
        override fun toString() = "$control on $layout"
    }

    private val controls = mapOf<String, NoticeStage.() -> Unit>(
        "profile menu" to { press("Profile menu"); assertTrue(count("Switch profile") > 0, "$name: the menu is open") },
        "search field" to { press("Search"); tap(nodes().first { it.config.contains(SemanticsActions.SetText) }.boundsInRoot.center) })
    private val uses = listOf("phone-390", "tablet-landscape", "desktop-1280", "web-1280")
        .flatMap { layout -> controls.keys.map { Use(it, layout) } } - Use("search field", "desktop-1280")

    @Test @Each("uses") fun theAppsOwnMenuAndSearchFieldHoldTheInstallBack(use: Use) = NoticeStage(NoticeLayout.named(use.layout), deterministicImages).use { stage ->
        stage.open(Screen.Home, 1f)
        stage.update(downloading = true); stage.frames(3)
        controls.getValue(use.control)(stage); stage.frames(20)
        stage.updateDownloaded(); stage.frames(20)
        assertEquals(0, stage.installs, "the $use is in use")
        assertEquals(1, stage.count("Update ready"), "the card waits beside the $use")
    }

    private fun NoticeStage.press(label: String) {
        fun SemanticsNode.says(): Boolean = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == label } ||
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } || children.any { it.says() }
        tap(nodes().first { it.config.contains(SemanticsActions.OnClick) && it.says() }.boundsInRoot.center)
        frames(20)
    }

    @Test fun aFinishedDownloadInstallsItselfOnceTheViewerIsDone() {
        for ((width, height) in windows) Stage(width, height).use { stage ->
            stage.startDownload()
            stage.type("Livi"); stage.elsewhere.requestFocus(); stage.frames()
            for (ask in asks.values) { stage.ask = ask; stage.frames(); stage.ask = null; stage.frames() }
            stage.ask = { InputPopup({}, PopupProperties(focusable = false)) { Text("A label") } }; stage.frames()
            stage.finishDownload()
            assertEquals(1, stage.platform.installs.size)
            assertTrue(stage.shows("Updating VIPTV to 0.1.1301…"))
        }
    }

    @Test fun theTvCardItselfHoldsNothingBack() = Stage(1920, 1080, television = true).use { stage ->
        stage.startDownload()
        assertTrue(stage.shows("Downloading update"))
        stage.finishDownload()
        assertEquals(1, stage.platform.installs.size)
    }

    private companion object { const val OPEN = "Remove Living room?" }
}
